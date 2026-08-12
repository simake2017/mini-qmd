package dev.mini.qmd.store;

import dev.mini.qmd.chunk.Chunk;
import dev.mini.qmd.chunk.Chunker;
import dev.mini.qmd.llm.LlmSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.sql.*;
import java.time.Instant;
import java.util.*;

/**
 * 向量存储层 — 嵌入生成 + 向量搜索。
 * <p>
 * 核心职责：
 * <ol>
 *   <li>管理 sqlite-vec 向量表（cosine distance）</li>
 *   <li>批量嵌入生成（子批次 32 + 失败降级单条）</li>
 *   <li>向量相似度搜索（两步查询：先向量后 JOIN）</li>
 * </ol>
 * <p>
 * sqlite-vec 不支持 JOIN 时同时 MATCH 和过滤，
 * 所以搜索分两步：先查向量表拿 hash_seq + distance，再 JOIN 取元数据。
 *
 * @see DocumentStore BM25 搜索（互补）
 * @see <a href="qmd:src/store.ts:1263">QMD vec0 table</a>
 */
public final class VectorStore {

    private static final Logger log = LoggerFactory.getLogger(VectorStore.class);

    /** 子批次大小 — 每次嵌入 32 个 chunk */
    // @see qmd:src/store.ts embed sub-batch
    private static final int EMBED_SUB_BATCH_SIZE = 32;

    private final Connection db;
    private final Chunker chunker;
    private volatile boolean vecTableReady = false;
    private int vectorDimension = -1;

    public VectorStore(Connection db) {
        this.db = db;
        this.chunker = new Chunker();
    }

    // ─── 向量表管理 ────────────────────────────────────

    /** sqlite-vec 是否可用（vec0 模块是否已加载） */
    private volatile boolean vecAvailable = true;

    /**
     * 确保向量表存在 — 首次嵌入时按实际维度创建。
     * <p>
     * 为什么延迟创建：维度由嵌入模型决定（embeddinggemma=768, nomic=768, ...），
     * 必须拿到第一个嵌入结果才知道维度。
     * <p>
     * 如果 sqlite-vec 未加载，标记不可用并跳过（BM25 仍然可用）。
     */
    private void ensureVecTable(int dimension) throws SQLException {
        if (vecTableReady && dimension == vectorDimension) return;
        if (!vecAvailable) return;

        try (var stmt = db.createStatement()) {
            stmt.execute("""
                    CREATE VIRTUAL TABLE IF NOT EXISTS vectors_vec
                    USING vec0(hash_seq TEXT PRIMARY KEY, embedding float[%d] distance_metric=cosine)
                    """.formatted(dimension));
        } catch (SQLException e) {
            if (e.getMessage() != null && e.getMessage().contains("vec0")) {
                log.warn("sqlite-vec 不可用，向量搜索已禁用: {}", e.getMessage());
                vecAvailable = false;
                return;
            }
            throw e;
        }
        vectorDimension = dimension;
        vecTableReady = true;
        log.info("向量表就绪: dim={}", dimension);
    }

    // ─── 嵌入生成 ──────────────────────────────────────

    /**
     * 为集合生成嵌入 — 分块 + 嵌入 + 入库。
     * <p>
     * 流程：
     * <ol>
     *   <li>查询未嵌入的文档</li>
     *   <li>每文档分块 → 批量嵌入（子批次 32）</li>
     *   <li>批量失败 → 降级单条嵌入</li>
     *   <li>写入 content_vectors + vectors_vec</li>
     * </ol>
     *
     * @param collectionName 集合名
     * @param session        LLM 会话（由 LlmSessionManager 提供）
     * @param modelFingerprint 嵌入模型指纹（换模型后自动重嵌入）
     * @return 嵌入的 chunk 数
     */
    public int generateEmbeddings(String collectionName, LlmSession session, String modelFingerprint) {
        log.info("开始生成嵌入: collection={}, model={}", collectionName, modelFingerprint);
        long start = System.nanoTime();
        int totalChunks = 0;

        try {
            // 查找未嵌入的活跃文档
            var pendingDocs = getPendingDocs(collectionName, modelFingerprint);
            log.info("待嵌入文档: {} 篇", pendingDocs.size());

            for (var doc : pendingDocs) {
                var chunks = chunker.chunkDocument(doc.body());
                if (chunks.isEmpty()) continue;

                // 提取 chunk 文本
                var texts = chunks.stream().map(Chunk::text).toList();

                // 批量嵌入（子批次 32，带缓存）
                List<float[]> embeddings;
                try {
                    embeddings = embedInSubBatches(session, texts, modelFingerprint);
                } catch (Exception e) {
                    log.warn("批量嵌入失败，降级单条: {}", e.getMessage());
                    try {
                        embeddings = embedIndividually(session, texts, modelFingerprint);
                    } catch (Exception e2) {
                        log.error("单条嵌入也失败: {}", e2.getMessage());
                        embeddings = List.of();
                    }
                }

                // 入库
                for (int seq = 0; seq < Math.min(chunks.size(), embeddings.size()); seq++) {
                    var chunk = chunks.get(seq);
                    var emb = embeddings.get(seq);

                    ensureVecTable(emb.length);
                    if (!vecAvailable) {
                        log.debug("sqlite-vec 不可用，跳过向量写入");
                        break;
                    }
                    insertVector(doc.hash(), seq, chunk.pos(), chunk.text(),
                            emb, modelFingerprint, chunks.size());
                    totalChunks++;
                }

                log.debug("文档嵌入完成: {}, {} chunks", doc.path(), chunks.size());
            }

        } catch (SQLException e) {
            throw new DocumentStore.StoreException("嵌入生成失败", e);
        }

        long elapsed = (System.nanoTime() - start) / 1_000_000;
        log.info("嵌入完成: {} chunks, 耗时 {}ms", totalChunks, elapsed);
        return totalChunks;
    }

    // ─── 向量搜索 ──────────────────────────────────────

    /**
     * 向量相似度搜索 — 两步查询。
     * <p>
     * Step 1: 用查询向量在 vectors_vec 中找最近邻
     * Step 2: JOIN content_vectors + documents 取元数据
     * <p>
     * 为什么两步：sqlite-vec 的 MATCH 操作不能与 JOIN 同时使用
     * （会导致 hang 或错误结果）。
     *
     * @param queryEmbedding 查询向量
     * @param limit          返回结果数
     * @param collectionName 集合过滤（null = 全部）
     * @return 按相似度降序的搜索结果
     */
    public List<SearchResult> searchVec(float[] queryEmbedding, int limit, String collectionName) {
        if (!vecTableReady || !vecAvailable) return List.of();

        try {
            // Step 1: 向量最近邻（多取 3 倍候选，后面过滤）
            // @see qmd:src/store.ts searchVec two-step
            var candidates = findNearestNeighbors(queryEmbedding, limit * 3);

            if (candidates.isEmpty()) return List.of();

            // Step 2: JOIN 取文档元数据
            var results = resolveMetadata(candidates, collectionName, limit);

            log.info("向量搜索: {} 候选 → {} 结果", candidates.size(), results.size());
            return results;

        } catch (SQLException e) {
            log.error("向量搜索失败: {}", e.getMessage());
            return List.of();
        }
    }

    // ─── 内部方法 ──────────────────────────────────────

    // ─── 嵌入缓存 ──────────────────────────────────────

    /**
     * 从缓存获取嵌入向量。
     *
     * @param textHash 文本的 SHA-256 哈希
     * @param model    模型名称
     * @return 嵌入向量，如果缓存未命中则返回 null
     */
    private float[] getEmbeddingFromCache(String textHash, String model) {
        try (var pstmt = db.prepareStatement("""
                SELECT embedding, dimension FROM embedding_cache
                WHERE text_hash = ? AND model = ?
                """)) {
            pstmt.setString(1, textHash);
            pstmt.setString(2, model);
            try (var rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    byte[] bytes = rs.getBytes("embedding");
                    int dimension = rs.getInt("dimension");
                    return bytesToFloats(bytes, dimension);
                }
            }
        } catch (SQLException e) {
            log.warn("读取嵌入缓存失败: {}", e.getMessage());
        }
        return null;
    }

    /**
     * 将嵌入向量写入缓存。
     *
     * @param textHash  文本的 SHA-256 哈希
     * @param embedding 嵌入向量
     * @param model     模型名称
     */
    private void putEmbeddingToCache(String textHash, float[] embedding, String model) {
        try (var pstmt = db.prepareStatement("""
                INSERT OR REPLACE INTO embedding_cache (text_hash, embedding, model, dimension, created_at)
                VALUES (?, ?, ?, ?, ?)
                """)) {
            pstmt.setString(1, textHash);
            pstmt.setBytes(2, floatsToBytes(embedding));
            pstmt.setString(3, model);
            pstmt.setInt(4, embedding.length);
            pstmt.setString(5, Instant.now().toString());
            pstmt.executeUpdate();
        } catch (SQLException e) {
            log.warn("写入嵌入缓存失败: {}", e.getMessage());
        }
    }

    /**
     * 计算文本的 SHA-256 哈希（用于缓存键）。
     */
    private String hashText(String text) {
        try {
            var md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            var hex = new StringBuilder();
            for (byte b : hash) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (Exception e) {
            log.warn("计算文本哈希失败: {}", e.getMessage());
            return text; // fallback: use text as key
        }
    }

    private List<float[]> embedInSubBatches(LlmSession session, List<String> texts, String model) throws Exception {
        var allResults = new ArrayList<float[]>();
        var textsToEmbed = new ArrayList<String>();
        var cachedResults = new HashMap<Integer, float[]>();

        // 检查缓存
        for (int i = 0; i < texts.size(); i++) {
            String textHash = hashText(texts.get(i));
            float[] cached = getEmbeddingFromCache(textHash, model);
            if (cached != null) {
                cachedResults.put(i, cached);
                log.debug("缓存命中: {}", texts.get(i).substring(0, Math.min(50, texts.get(i).length())));
            } else {
                textsToEmbed.add(texts.get(i));
            }
        }

        log.info("嵌入缓存: {}/{} 命中", cachedResults.size(), texts.size());

        // 批量嵌入未缓存的文本
        var embeddedResults = new ArrayList<float[]>();
        if (!textsToEmbed.isEmpty()) {
            for (int i = 0; i < textsToEmbed.size(); i += EMBED_SUB_BATCH_SIZE) {
                var subBatch = textsToEmbed.subList(i, Math.min(i + EMBED_SUB_BATCH_SIZE, textsToEmbed.size()));
                var batchResults = session.embedBatch(subBatch, false);
                embeddedResults.addAll(batchResults);

                // 写入缓存
                for (int j = 0; j < subBatch.size(); j++) {
                    String textHash = hashText(subBatch.get(j));
                    putEmbeddingToCache(textHash, batchResults.get(j), model);
                }
            }
        }

        // 合并结果（按原始顺序）
        int embeddedIdx = 0;
        for (int i = 0; i < texts.size(); i++) {
            if (cachedResults.containsKey(i)) {
                allResults.add(cachedResults.get(i));
            } else {
                allResults.add(embeddedResults.get(embeddedIdx++));
            }
        }

        return allResults;
    }

    private List<float[]> embedIndividually(LlmSession session, List<String> texts, String model) throws Exception {
        var results = new ArrayList<float[]>();
        for (String text : texts) {
            try {
                // 检查缓存
                String textHash = hashText(text);
                float[] cached = getEmbeddingFromCache(textHash, model);
                if (cached != null) {
                    results.add(cached);
                    continue;
                }

                // 嵌入
                float[] emb = session.embed(text, false);
                results.add(emb);

                // 写入缓存
                putEmbeddingToCache(textHash, emb, model);
            } catch (Exception e) {
                log.warn("单条嵌入失败: {}", e.getMessage());
                // 插入零向量占位（后续可重试）
                results.add(new float[vectorDimension > 0 ? vectorDimension : 8]);
            }
        }
        return results;
    }

    private record PendingDoc(String hash, String path, String body) {}

    private List<PendingDoc> getPendingDocs(String collection, String fingerprint) throws SQLException {
        var docs = new ArrayList<PendingDoc>();
        try (var pstmt = db.prepareStatement("""
                SELECT d.hash, d.path, content.doc
                FROM documents d
                JOIN content ON content.hash = d.hash
                WHERE d.collection = ? AND d.active = 1
                  AND NOT EXISTS (
                      SELECT 1 FROM content_vectors cv
                      WHERE cv.hash = d.hash AND cv.embed_fingerprint = ?
                  )
                """)) {
            pstmt.setString(1, collection);
            pstmt.setString(2, fingerprint);
            try (var rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    docs.add(new PendingDoc(rs.getString("hash"), rs.getString("path"), rs.getString("doc")));
                }
            }
        }
        return docs;
    }

    private void insertVector(String hash, int seq, int pos, String chunkText,
                              float[] emb, String fingerprint, int totalChunks) throws SQLException {
        String hashSeq = hash + ":" + seq;
        String now = Instant.now().toString();

        // 写入 content_vectors 元数据
        try (var pstmt = db.prepareStatement("""
                INSERT OR REPLACE INTO content_vectors(hash, seq, pos, model, embed_fingerprint, total_chunks, embedded_at)
                VALUES(?, ?, ?, ?, ?, ?, ?)
                """)) {
            pstmt.setString(1, hash);
            pstmt.setInt(2, seq);
            pstmt.setInt(3, pos);
            pstmt.setString(4, "daemon");
            pstmt.setString(5, fingerprint);
            pstmt.setInt(6, totalChunks);
            pstmt.setString(7, now);
            pstmt.executeUpdate();
        }

        // 写入 vectors_vec 向量数据
        try (var pstmt = db.prepareStatement(
                "INSERT OR REPLACE INTO vectors_vec(hash_seq, embedding) VALUES(?, ?)")) {
            pstmt.setString(1, hashSeq);
            pstmt.setBytes(2, floatsToBytes(emb));
            pstmt.executeUpdate();
        }
    }

    private record VecCandidate(String hashSeq, double distance) {}

    private List<VecCandidate> findNearestNeighbors(float[] queryVec, int k) throws SQLException {
        var candidates = new ArrayList<VecCandidate>();
        try (var pstmt = db.prepareStatement(
                "SELECT hash_seq, distance FROM vectors_vec WHERE embedding MATCH ? AND k = ?")) {
            pstmt.setBytes(1, floatsToBytes(queryVec));
            pstmt.setInt(2, k);
            try (var rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    candidates.add(new VecCandidate(rs.getString("hash_seq"), rs.getDouble("distance")));
                }
            }
        }
        return candidates;
    }

    private List<SearchResult> resolveMetadata(List<VecCandidate> candidates,
                                               String collectionName, int limit) throws SQLException {
        var results = new ArrayList<SearchResult>();

        for (var c : candidates) {
            if (results.size() >= limit) break;

            // 解析 hash_seq → hash + seq
            String[] parts = c.hashSeq.split(":");
            if (parts.length < 2) continue;
            String hash = parts[0];
            int seq = Integer.parseInt(parts[1]);

            try (var pstmt = db.prepareStatement("""
                    SELECT d.id, d.collection, d.path, d.title, d.hash, content.doc, d.modified_at
                    FROM documents d
                    JOIN content ON content.hash = d.hash
                    JOIN content_vectors cv ON cv.hash = d.hash AND cv.seq = ?
                    WHERE d.hash = ? AND d.active = 1
                    """ + (collectionName != null ? " AND d.collection = ?" : ""))) {

                pstmt.setInt(1, seq);
                pstmt.setString(2, hash);
                if (collectionName != null) pstmt.setString(3, collectionName);

                try (var rs = pstmt.executeQuery()) {
                    if (rs.next()) {
                        var doc = new Document(
                                rs.getLong("id"), rs.getString("collection"),
                                rs.getString("path"), rs.getString("title"),
                                rs.getString("hash"), rs.getString("doc"),
                                true, rs.getString("modified_at")
                        );
                        // cosine distance → similarity score
                        double score = 1.0 - c.distance();
                        results.add(new SearchResult(doc, score, "vec"));
                    }
                }
            }
        }
        return results;
    }

    /**
     * float[] → byte[]（sqlite-vec 格式：little-endian float32）。
     */
    static byte[] floatsToBytes(float[] floats) {
        var buf = ByteBuffer.allocate(floats.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (float f : floats) buf.putFloat(f);
        return buf.array();
    }

    /**
     * byte[] → float[]（从 sqlite-vec 格式读取）。
     */
    static float[] bytesToFloats(byte[] bytes, int dimension) {
        var buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        float[] floats = new float[dimension];
        for (int i = 0; i < dimension; i++) {
            floats[i] = buf.getFloat();
        }
        return floats;
    }
}
