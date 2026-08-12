package dev.mini.qmd.store;

import dev.mini.qmd.chunk.Chunk;
import dev.mini.qmd.chunk.Chunker;
import dev.mini.qmd.chunk.CjkNormalizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.stream.Stream;

/**
 * 文档存储层 — SQLite + FTS5 全文检索。
 * <p>
 * 核心职责：
 * <ol>
 *   <li>DB schema 初始化（6 张表 + FTS5 虚表 + 同步触发器）</li>
 *   <li>索引管线：扫描文件 → SHA-256 → diff → 入库</li>
 *   <li>BM25 全文搜索：CTE 强制 FTS5 先行 + 分数归一化</li>
 *   <li>集合管理：CRUD</li>
 * </ol>
 * <p>
 * 对照 QMD {@code store.ts} 的 {@code initializeDatabase / reindexCollection / searchFTS}。
 *
 * @see Document 文档记录
 * @see SearchResult 搜索结果
 * @see FtsQueryBuilder FTS5 查询构建
 * @see <a href="qmd:src/store.ts:957-1061">QMD initializeDatabase</a>
 */
public final class DocumentStore implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(DocumentStore.class);

    /** 默认排除目录 — 不索引这些目录下的文件 */
    // @see qmd:src/store.ts:1378
    private static final Set<String> EXCLUDE_DIRS = Set.of(
            "node_modules", ".git", ".cache", "vendor", "dist", "build"
    );

    private final Connection db;
    private final Chunker chunker;

    // ─── 构造与生命周期 ────────────────────────────────

    /**
     * 创建或打开数据库。
     *
     * @param dbPath 数据库文件路径（":memory:" 用于测试）
     */
    public DocumentStore(String dbPath) {
        this.chunker = new Chunker();
        try {
            this.db = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
            initializeDatabase();
            log.info("DocumentStore 打开: {}", dbPath);
        } catch (SQLException e) {
            throw new StoreException("无法打开数据库: " + dbPath, e);
        }
    }

    /**
     * 获取底层数据库连接（高级用途：向量搜索等需要直接操作）。
     */
    public Connection getConnection() {
        return db;
    }

    @Override
    public void close() {
        try {
            if (db != null && !db.isClosed()) {
                db.close();
                log.info("DocumentStore 已关闭");
            }
        } catch (SQLException e) {
            log.warn("关闭数据库时出错: {}", e.getMessage());
        }
    }

    // ─── DB Schema 初始化 ──────────────────────────────

    /**
     * 初始化数据库 schema — 建表 + 索引 + FTS5 虚表 + 触发器。
     * <p>
     * 使用 CREATE TABLE IF NOT EXISTS，幂等安全。
     * PRAGMA 设置：
     * <ul>
     *   <li>WAL 模式 — 并发读写，读者不阻塞写者</li>
     *   <li>busy_timeout = 120s — SQLite 锁等待（QMD 同值）</li>
     *   <li>foreign_keys = ON — 内容寻址的级联删除</li>
     * </ul>
     *
     * @see <a href="qmd:src/store.ts:957-1061">QMD initializeDatabase</a>
     */
    private void initializeDatabase() throws SQLException {
        try (var stmt = db.createStatement()) {
            // WAL 模式 — 读者不阻塞写者，适合并发搜索 + 索引
            stmt.execute("PRAGMA journal_mode=WAL");
            // busy_timeout — 防止并发写入时立即失败
            stmt.execute("PRAGMA busy_timeout=120000");
            stmt.execute("PRAGMA foreign_keys=ON");
        }

        // 1. 内容寻址存储 — SHA-256 主键，去重同内容文件
        // @see qmd:src/store.ts:976-982
        executeSql("""
                CREATE TABLE IF NOT EXISTS content (
                    hash TEXT PRIMARY KEY,
                    doc TEXT NOT NULL,
                    created_at TEXT NOT NULL
                )
                """);

        // 2. 文档表 — 文件→内容映射
        // @see qmd:src/store.ts:986-999
        executeSql("""
                CREATE TABLE IF NOT EXISTS documents (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    collection TEXT NOT NULL,
                    path TEXT NOT NULL,
                    title TEXT NOT NULL,
                    hash TEXT NOT NULL,
                    created_at TEXT NOT NULL,
                    modified_at TEXT NOT NULL,
                    active INTEGER NOT NULL DEFAULT 1,
                    FOREIGN KEY (hash) REFERENCES content(hash) ON DELETE CASCADE,
                    UNIQUE(collection, path)
                )
                """);

        // 索引 — 加速按集合/哈希/路径查询
        executeSql("CREATE INDEX IF NOT EXISTS idx_documents_collection ON documents(collection, active)");
        executeSql("CREATE INDEX IF NOT EXISTS idx_documents_hash ON documents(hash)");
        executeSql("CREATE INDEX IF NOT EXISTS idx_documents_path ON documents(path, active)");

        // 3. LLM 缓存 — 缓存查询扩展/重排结果
        // @see qmd:src/store.ts:1006-1012
        executeSql("""
                CREATE TABLE IF NOT EXISTS llm_cache (
                    hash TEXT PRIMARY KEY,
                    result TEXT NOT NULL,
                    created_at TEXT NOT NULL
                )
                """);

        // 4. 嵌入元数据 — chunk 级别的嵌入记录
        // @see qmd:src/store.ts:1016-1027
        executeSql("""
                CREATE TABLE IF NOT EXISTS content_vectors (
                    hash TEXT NOT NULL,
                    seq INTEGER NOT NULL DEFAULT 0,
                    pos INTEGER NOT NULL DEFAULT 0,
                    model TEXT NOT NULL,
                    embed_fingerprint TEXT NOT NULL DEFAULT '',
                    total_chunks INTEGER NOT NULL DEFAULT 1,
                    embedded_at TEXT NOT NULL,
                    PRIMARY KEY (hash, seq)
                )
                """);

        // 嵌入缓存 — 缓存已计算的嵌入向量，避免重复计算
        executeSql("""
                CREATE TABLE IF NOT EXISTS embedding_cache (
                    text_hash TEXT PRIMARY KEY,
                    embedding BLOB NOT NULL,
                    model TEXT NOT NULL,
                    dimension INTEGER NOT NULL,
                    created_at TEXT NOT NULL
                )
                """);

        // 5. 集合配置 — DB 自包含（不依赖外部 YAML）
        // @see qmd:src/store.ts:1030-1040
        executeSql("""
                CREATE TABLE IF NOT EXISTS store_collections (
                    name TEXT PRIMARY KEY,
                    path TEXT NOT NULL,
                    pattern TEXT NOT NULL DEFAULT '**/*.md',
                    ignore_patterns TEXT,
                    include_by_default INTEGER DEFAULT 1,
                    update_command TEXT,
                    context TEXT
                )
                """);

        // 6. KV 配置
        // @see qmd:src/store.ts:1043-1048
        executeSql("""
                CREATE TABLE IF NOT EXISTS store_config (
                    key TEXT PRIMARY KEY,
                    value TEXT
                )
                """);

        // 7. FTS5 全文索引 — porter 词干提取 + unicode61 分词
        // @see qmd:src/store.ts:1051-1056
        executeSql("""
                CREATE VIRTUAL TABLE IF NOT EXISTS documents_fts USING fts5(
                    filepath, title, body,
                    tokenize='porter unicode61'
                )
                """);

        // FTS 同步触发器 — INSERT/UPDATE/DELETE documents 时自动同步到 documents_fts
        applyFtsSyncTriggers();

        log.debug("数据库 schema 初始化完成");
    }

    /**
     * 创建 FTS5 同步触发器。
     * <p>
     * 当 documents 表发生 INSERT/UPDATE/DELETE 时，自动同步到 documents_fts。
     * 生产环境索引时会在 Java 侧先做 CJK 规范化再写入 FTS（触发器处理的是
     * 非 CJK 路径的直接写入）。
     *
     * @see <a href="qmd:src/store.ts:800-852">QMD applyFtsSyncTriggers</a>
     */
    private void applyFtsSyncTriggers() throws SQLException {
        // INSERT 触发器：新文档入 FTS
        executeSql("DROP TRIGGER IF EXISTS documents_ai");
        executeSql("""
                CREATE TRIGGER documents_ai AFTER INSERT ON documents
                WHEN new.active = 1
                BEGIN
                    INSERT INTO documents_fts(rowid, filepath, title, body)
                    SELECT
                        new.id,
                        new.collection || '/' || new.path,
                        new.title,
                        (SELECT doc FROM content WHERE hash = new.hash)
                    WHERE new.active = 1;
                END
                """);

        // DELETE 触发器：从 FTS 移除
        executeSql("DROP TRIGGER IF EXISTS documents_ad");
        executeSql("""
                CREATE TRIGGER documents_ad AFTER DELETE ON documents BEGIN
                    DELETE FROM documents_fts WHERE rowid = old.id;
                END
                """);

        // UPDATE 触发器：更新或移除
        executeSql("DROP TRIGGER IF EXISTS documents_au");
        executeSql("""
                CREATE TRIGGER documents_au AFTER UPDATE ON documents
                BEGIN
                    DELETE FROM documents_fts WHERE rowid = old.id AND new.active = 0;
                    INSERT OR REPLACE INTO documents_fts(rowid, filepath, title, body)
                    SELECT
                        new.id,
                        new.collection || '/' || new.path,
                        new.title,
                        (SELECT doc FROM content WHERE hash = new.hash)
                    WHERE new.active = 1;
                END
                """);
    }

    // ─── 索引管线 ──────────────────────────────────────

    /**
     * 索引结果统计。
     */
    public record ReindexResult(int indexed, int updated, int unchanged, int removed) {}

    /**
     * 索引一个集合 — 扫描文件目录，与 DB diff，增量更新。
     * <p>
     * 流程：
     * <ol>
     *   <li>Files.walk + glob 过滤 → 文件列表</li>
     *   <li>每文件：读内容 → SHA-256 → 与 DB 现有记录 diff</li>
     *   <li>新增/更新/跳过 → 写入 documents + content 表</li>
     *   <li>不在扫描结果中的旧文档 → 标记 inactive</li>
     *   <li>清理孤儿 content（无 document 引用的 hash）</li>
     * </ol>
     *
     * @param collectionName 集合名
     * @param collectionPath 集合根目录绝对路径
     * @param globPattern    文件匹配模式（如 "*.md"）
     * @return 索引统计
     * @see <a href="qmd:src/store.ts:1366-1469">QMD reindexCollection</a>
     */
    public ReindexResult reindexCollection(String collectionName, Path collectionPath, String globPattern) {
        log.info("开始索引集合 '{}': {} (pattern: {})", collectionName, collectionPath, globPattern);
        long start = System.nanoTime();

        String now = Instant.now().toString();
        int indexed = 0, updated = 0, unchanged = 0, removed = 0;

        try {
            // 注册集合
            upsertCollection(collectionName, collectionPath.toString(), globPattern);

            // 扫描文件
            var files = scanFiles(collectionPath, globPattern);
            var seenPaths = new HashSet<String>();

            PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + globPattern);

            for (Path file : files) {
                String relativePath = collectionPath.relativize(file).toString().replace('\\', '/');

                // 过滤隐藏文件/目录
                if (Arrays.stream(relativePath.split("/")).anyMatch(p -> p.startsWith("."))) continue;
                // 过滤排除目录
                if (Arrays.stream(relativePath.split("/")).anyMatch(EXCLUDE_DIRS::contains)) continue;
                // glob 匹配
                if (!matcher.matches(file.getFileName())) continue;

                seenPaths.add(relativePath);

                String content;
                try {
                    content = java.nio.file.Files.readString(file, StandardCharsets.UTF_8);
                } catch (IOException e) {
                    log.warn("无法读取文件: {}", file);
                    continue;
                }
                if (content.isBlank()) continue;

                String hash = sha256(content);
                String title = extractTitle(content, relativePath);

                // 查找现有文档
                var existing = findDocument(collectionName, relativePath);

                if (existing != null) {
                    if (existing.hash().equals(hash)) {
                        unchanged++;
                    } else {
                        // 内容变化 → 更新
                        insertContent(hash, content, now);
                        updateDocument(existing.id(), title, hash, now);
                        updated++;
                    }
                } else {
                    // 新文件
                    insertContent(hash, content, now);
                    insertDocument(collectionName, relativePath, title, hash, now, now);
                    indexed++;
                }
            }

            // 停用不在扫描结果中的文档
            removed = deactivateRemovedDocuments(collectionName, seenPaths);

            // 清理孤儿 content
            cleanupOrphanedContent();

        } catch (SQLException | IOException e) {
            throw new StoreException("索引集合失败: " + collectionName, e);
        }

        long elapsed = (System.nanoTime() - start) / 1_000_000;
        log.info("索引完成 '{}': indexed={}, updated={}, unchanged={}, removed={}, 耗时 {}ms",
                collectionName, indexed, updated, unchanged, removed, elapsed);

        return new ReindexResult(indexed, updated, unchanged, removed);
    }

    // ─── BM25 全文搜索 ─────────────────────────────────

    /**
     * BM25 全文搜索。
     * <p>
     * 使用 CTE 强制 FTS5 先执行 MATCH，再 JOIN documents 过滤。
     * 没有 CTE 时，SQLite 优化器可能放弃 FTS5 索引导致全表扫描。
     * <p>
     * BM25 权重：filepath=1.5, title=4.0, body=1.0。
     * 分数归一化：{@code |bm25| / (1 + |bm25|)}，映射到 [0, 1)。
     *
     * @param query          用户查询（自然语言）
     * @param limit          返回结果上限
     * @param collectionName 集合过滤（null = 全部集合）
     * @return 按分数降序的搜索结果
     * @see <a href="qmd:src/store.ts:3567-3635">QMD searchFTS</a>
     */
    public List<SearchResult> searchFTS(String query, int limit, String collectionName) {
        String ftsQuery = FtsQueryBuilder.build(query);
        if (ftsQuery == null) return List.of();

        // CTE 强制 FTS5 先行 — 防止优化器放弃 FTS 索引
        // @see qmd:src/store.ts:3571-3575
        int ftsLimit = collectionName != null ? limit * 10 : limit;

        // 文本块 SQL — 清晰可读
        String sql = """
                WITH fts_matches AS (
                    SELECT rowid, bm25(documents_fts, 1.5, 4.0, 1.0) as bm25_score
                    FROM documents_fts
                    WHERE documents_fts MATCH ?
                    ORDER BY bm25_score ASC
                    LIMIT ?
                )
                SELECT
                    d.id, d.collection, d.path, d.title, d.hash,
                    content.doc as body, d.active, d.modified_at,
                    fm.bm25_score
                FROM fts_matches fm
                JOIN documents d ON d.id = fm.rowid
                JOIN content ON content.hash = d.hash
                WHERE d.active = 1
                """ +
                (collectionName != null ? " AND d.collection = ?" : "") +
                " ORDER BY fm.bm25_score ASC LIMIT ?";

        try (var pstmt = db.prepareStatement(sql)) {
            pstmt.setString(1, ftsQuery);
            pstmt.setInt(2, ftsLimit);

            int paramIdx = 3;
            if (collectionName != null) {
                pstmt.setString(paramIdx++, collectionName);
            }
            pstmt.setInt(paramIdx, limit);

            var results = new ArrayList<SearchResult>();
            try (var rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    var doc = new Document(
                            rs.getLong("id"),
                            rs.getString("collection"),
                            rs.getString("path"),
                            rs.getString("title"),
                            rs.getString("hash"),
                            rs.getString("body"),
                            true,
                            rs.getString("modified_at")
                    );
                    // BM25 负分归一化到 [0, 1)
                    // @see qmd:src/store.ts:3620
                    double bm25 = rs.getDouble("bm25_score");
                    double score = Math.abs(bm25) / (1 + Math.abs(bm25));

                    results.add(new SearchResult(doc, score, "fts"));
                }
            }

            log.info("FTS 搜索: query='{}', ftsQuery='{}', 结果 {} 条, 集合={}",
                    query, ftsQuery, results.size(), collectionName);
            return Collections.unmodifiableList(results);

        } catch (SQLException e) {
            log.error("FTS 搜索失败: query='{}', error={}", query, e.getMessage());
            return List.of();
        }
    }

    /**
     * BM25 搜索（全集合，默认 20 条）。
     */
    public List<SearchResult> searchFTS(String query) {
        return searchFTS(query, 20, null);
    }

    // ─── 文档检索 ──────────────────────────────────────

    /**
     * 按集合+路径获取文档。
     * @see <a href="qmd:src/store.ts:4176">QMD get</a>
     */
    public Document getDocument(String collection, String path) {
        return findDocument(collection, path);
    }

    /**
     * 按 docid 获取文档（hash 前 6 位匹配）。
     * @see <a href="qmd:src/store.ts:2917">QMD findDocumentByDocid</a>
     */
    public Document getDocumentByDocid(String docid) {
        String cleanId = docid.startsWith("#") ? docid.substring(1) : docid;
        try (var pstmt = db.prepareStatement("""
                SELECT d.id, d.collection, d.path, d.title, d.hash, content.doc, d.active, d.modified_at
                FROM documents d
                JOIN content ON content.hash = d.hash
                WHERE d.active = 1 AND d.hash LIKE ?
                LIMIT 1
                """)) {
            pstmt.setString(1, cleanId + "%");
            try (var rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    return new Document(rs.getLong("id"), rs.getString("collection"),
                            rs.getString("path"), rs.getString("title"),
                            rs.getString("hash"), rs.getString("doc"),
                            true, rs.getString("modified_at"));
                }
            }
        } catch (SQLException e) {
            log.warn("按 docid 查找失败: {}", e.getMessage());
        }
        return null;
    }

    /**
     * 按虚拟路径（qmd://collection/path）获取文档。
     */
    public Document getDocumentByVirtualPath(String virtualPath) {
        var parsed = VirtualPath.parse(virtualPath);
        if (parsed == null) return null;
        return findDocument(parsed.collection(), parsed.path());
    }

    /**
     * 批量获取文档 — 支持 glob 模式和逗号分隔列表。
     * @see <a href="qmd:src/store.ts:4338">QMD multi-get</a>
     */
    public List<Document> multiGet(String pattern, int maxBytes) {
        var results = new ArrayList<Document>();

        // 逗号分隔 → 逐路径查找
        if (pattern.contains(",")) {
            for (String p : pattern.split(",")) {
                String trimmed = p.trim();
                if (trimmed.isEmpty()) continue;
                var doc = resolveAndGet(trimmed);
                if (doc != null) results.add(doc);
            }
            return results;
        }

        // glob 模式 → 模糊匹配
        try (var pstmt = db.prepareStatement("""
                SELECT d.id, d.collection, d.path, d.title, d.hash, content.doc, d.modified_at
                FROM documents d
                JOIN content ON content.hash = d.hash
                WHERE d.active = 1 AND (d.path LIKE ? OR d.collection || '/' || d.path LIKE ?)
                LIMIT 100
                """)) {
            String globSql = pattern.replace("**/", "%").replace("*", "%");
            pstmt.setString(1, globSql);
            pstmt.setString(2, globSql);
            try (var rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    String body = rs.getString("doc");
                    if (maxBytes > 0 && body.length() > maxBytes) {
                        body = body.substring(0, maxBytes);
                    }
                    results.add(new Document(rs.getLong("id"), rs.getString("collection"),
                            rs.getString("path"), rs.getString("title"),
                            rs.getString("hash"), body,
                            true, rs.getString("modified_at")));
                }
            }
        } catch (SQLException e) {
            log.warn("multiGet 失败: {}", e.getMessage());
        }
        return results;
    }

    /**
     * 获取文档体内容（支持行号范围）。
     */
    public String getDocumentBody(String collection, String path, int fromLine, int maxLines) {
        var doc = findDocument(collection, path);
        if (doc == null || doc.body() == null) return null;

        if (fromLine <= 0 && maxLines <= 0) return doc.body();

        String[] lines = doc.body().split("\n", -1);
        int start = Math.max(0, fromLine - 1);
        int end = maxLines > 0 ? Math.min(lines.length, start + maxLines) : lines.length;

        var sb = new StringBuilder();
        for (int i = start; i < end; i++) {
            if (i > start) sb.append('\n');
            sb.append(lines[i]);
        }
        return sb.toString();
    }

    /**
     * 文档分块 — 获取指定文档的所有 chunk。
     */
    public List<Chunk> getDocumentChunks(String collectionName, String path) {
        var doc = findDocument(collectionName, path);
        if (doc == null || doc.body() == null) return List.of();
        return chunker.chunkDocument(doc.body());
    }

    private Document resolveAndGet(String pathOrId) {
        if (pathOrId.startsWith("#") || pathOrId.matches("[a-f0-9]{6,}")) {
            return getDocumentByDocid(pathOrId);
        }
        if (pathOrId.startsWith("qmd://")) {
            return getDocumentByVirtualPath(pathOrId);
        }
        // 尝试在所有集合中匹配路径
        try (var pstmt = db.prepareStatement(
                "SELECT collection, path FROM documents WHERE active = 1 AND path = ? LIMIT 1")) {
            pstmt.setString(1, pathOrId);
            try (var rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    return findDocument(rs.getString("collection"), rs.getString("path"));
                }
            }
        } catch (SQLException ignored) {}
        return null;
    }

    // ─── 集合管理 ──────────────────────────────────────

    /** 列出所有集合 */
    public List<String> listCollections() {
        try (var stmt = db.prepareStatement("SELECT name FROM store_collections ORDER BY name");
             var rs = stmt.executeQuery()) {
            var names = new ArrayList<String>();
            while (rs.next()) names.add(rs.getString("name"));
            return names;
        } catch (SQLException e) {
            throw new StoreException("列出集合失败", e);
        }
    }

    /** 获取集合详细信息 */
    public CollectionInfo getCollectionInfo(String name) {
        try (var pstmt = db.prepareStatement(
                "SELECT name, path, pattern, ignore_patterns, include_by_default, update_command, context FROM store_collections WHERE name = ?")) {
            pstmt.setString(1, name);
            try (var rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    int docCount = 0;
                    try (var c = db.prepareStatement(
                            "SELECT COUNT(*) FROM documents WHERE collection = ? AND active = 1")) {
                        c.setString(1, name);
                        try (var cr = c.executeQuery()) { if (cr.next()) docCount = cr.getInt(1); }
                    }
                    return new CollectionInfo(
                            rs.getString("name"), rs.getString("path"),
                            rs.getString("pattern"), rs.getString("ignore_patterns"),
                            rs.getInt("include_by_default") == 1,
                            rs.getString("update_command"), rs.getString("context"),
                            docCount
                    );
                }
            }
        } catch (SQLException e) {
            throw new StoreException("获取集合信息失败", e);
        }
        return null;
    }

    /** 集合详情 record */
    public record CollectionInfo(String name, String path, String pattern, String ignorePatterns,
                                  boolean includeByDefault, String updateCommand, String context,
                                  int documentCount) {}

    /** 删除集合 */
    public boolean removeCollection(String name) {
        try {
            // 停用该集合所有文档
            try (var pstmt = db.prepareStatement("UPDATE documents SET active = 0 WHERE collection = ?")) {
                pstmt.setString(1, name);
                pstmt.executeUpdate();
            }
            // 删除集合记录
            try (var pstmt = db.prepareStatement("DELETE FROM store_collections WHERE name = ?")) {
                pstmt.setString(1, name);
                int deleted = pstmt.executeUpdate();
                cleanupOrphanedContent();
                log.info("集合 '{}' 已删除", name);
                return deleted > 0;
            }
        } catch (SQLException e) {
            throw new StoreException("删除集合失败", e);
        }
    }

    /** 重命名集合 */
    public boolean renameCollection(String oldName, String newName) {
        try {
            try (var pstmt = db.prepareStatement("UPDATE store_collections SET name = ? WHERE name = ?")) {
                pstmt.setString(1, newName);
                pstmt.setString(2, oldName);
                pstmt.executeUpdate();
            }
            try (var pstmt = db.prepareStatement("UPDATE documents SET collection = ? WHERE collection = ?")) {
                pstmt.setString(1, newName);
                pstmt.setString(2, oldName);
                pstmt.executeUpdate();
            }
            log.info("集合 '{}' → '{}'", oldName, newName);
            return true;
        } catch (SQLException e) {
            throw new StoreException("重命名集合失败", e);
        }
    }

    /** 设置集合 include/exclude */
    public void setCollectionInclude(String name, boolean include) {
        try (var pstmt = db.prepareStatement(
                "UPDATE store_collections SET include_by_default = ? WHERE name = ?")) {
            pstmt.setInt(1, include ? 1 : 0);
            pstmt.setString(2, name);
            pstmt.executeUpdate();
        } catch (SQLException e) {
            throw new StoreException("设置集合可见性失败", e);
        }
    }

    /** 设置集合更新命令 */
    public void setCollectionUpdateCmd(String name, String command) {
        try (var pstmt = db.prepareStatement(
                "UPDATE store_collections SET update_command = ? WHERE name = ?")) {
            pstmt.setString(1, command);
            pstmt.setString(2, name);
            pstmt.executeUpdate();
        } catch (SQLException e) {
            throw new StoreException("设置更新命令失败", e);
        }
    }

    /**
     * 获取索引状态。
     */
    public Map<String, Integer> getStatus() {
        var status = new LinkedHashMap<String, Integer>();
        try (var stmt = db.createStatement()) {
            try (var rs = stmt.executeQuery("SELECT COUNT(*) FROM documents WHERE active = 1")) {
                rs.next();
                status.put("activeDocuments", rs.getInt(1));
            }
            try (var rs = stmt.executeQuery("SELECT COUNT(*) FROM content")) {
                rs.next();
                status.put("contentEntries", rs.getInt(1));
            }
            try (var rs = stmt.executeQuery("SELECT COUNT(*) FROM store_collections")) {
                rs.next();
                status.put("collections", rs.getInt(1));
            }
        } catch (SQLException e) {
            throw new StoreException("获取状态失败", e);
        }
        return status;
    }

    // ─── 内部方法 ──────────────────────────────────────

    /**
     * 扫描目录下匹配 glob 的所有文件。
     */
    private List<Path> scanFiles(Path root, String globPattern) throws IOException {
        var matcher = java.nio.file.FileSystems.getDefault().getPathMatcher("glob:" + globPattern);
        try (Stream<Path> walk = java.nio.file.Files.walk(root)) {
            return walk
                    .filter(java.nio.file.Files::isRegularFile)
                    .filter(p -> {
                        String rel = root.relativize(p).toString();
                        // 过滤隐藏文件和排除目录
                        boolean excluded = Arrays.stream(rel.split("[/\\\\]"))
                                .anyMatch(part -> part.startsWith(".") || EXCLUDE_DIRS.contains(part));
                        if (excluded) return false;
                        // glob 匹配
                        return matcher.matches(root.relativize(p));
                    })
                    .toList();
        }
    }

    /**
     * SHA-256 内容哈希。
     */
    static String sha256(String content) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(content.getBytes(StandardCharsets.UTF_8));
            var hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new StoreException("SHA-256 不可用", e);
        }
    }

    /**
     * 提取文档标题 — 优先 markdown H1，否则用文件名。
     */
    static String extractTitle(String content, String relativePath) {
        // 尝试从 # 开头的行提取
        for (String line : content.split("\n", 20)) {
            String trimmed = line.trim();
            if (trimmed.startsWith("# ") && !trimmed.startsWith("## ")) {
                return trimmed.substring(2).trim();
            }
        }
        // fallback：文件名（去掉扩展名）
        String filename = Paths.get(relativePath).getFileName().toString();
        int dot = filename.lastIndexOf('.');
        return dot > 0 ? filename.substring(0, dot) : filename;
    }

    private Document findDocument(String collection, String path) {
        try (var pstmt = db.prepareStatement(
                "SELECT id, collection, path, title, hash, modified_at FROM documents WHERE collection = ? AND path = ? AND active = 1")) {
            pstmt.setString(1, collection);
            pstmt.setString(2, path);
            try (var rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    // 获取 body
                    String body = getBody(rs.getString("hash"));
                    return new Document(
                            rs.getLong("id"), rs.getString("collection"),
                            rs.getString("path"), rs.getString("title"),
                            rs.getString("hash"), body, true,
                            rs.getString("modified_at")
                    );
                }
            }
        } catch (SQLException e) {
            log.warn("查找文档失败: {}/{}", collection, path);
        }
        return null;
    }

    private String getBody(String hash) {
        try (var pstmt = db.prepareStatement("SELECT doc FROM content WHERE hash = ?")) {
            pstmt.setString(1, hash);
            try (var rs = pstmt.executeQuery()) {
                return rs.next() ? rs.getString("doc") : null;
            }
        } catch (SQLException e) {
            return null;
        }
    }

    private void insertContent(String hash, String content, String now) throws SQLException {
        try (var pstmt = db.prepareStatement("INSERT OR IGNORE INTO content(hash, doc, created_at) VALUES(?, ?, ?)")) {
            pstmt.setString(1, hash);
            pstmt.setString(2, content);
            pstmt.setString(3, now);
            pstmt.executeUpdate();
        }
    }

    private void insertDocument(String collection, String path, String title, String hash,
                                String createdAt, String modifiedAt) throws SQLException {
        try (var pstmt = db.prepareStatement(
                "INSERT OR REPLACE INTO documents(collection, path, title, hash, created_at, modified_at, active) VALUES(?, ?, ?, ?, ?, ?, 1)")) {
            pstmt.setString(1, collection);
            pstmt.setString(2, path);
            pstmt.setString(3, title);
            pstmt.setString(4, hash);
            pstmt.setString(5, createdAt);
            pstmt.setString(6, modifiedAt);
            pstmt.executeUpdate();
        }
    }

    private void updateDocument(long id, String title, String hash, String modifiedAt) throws SQLException {
        try (var pstmt = db.prepareStatement(
                "UPDATE documents SET title = ?, hash = ?, modified_at = ? WHERE id = ?")) {
            pstmt.setString(1, title);
            pstmt.setString(2, hash);
            pstmt.setString(3, modifiedAt);
            pstmt.setLong(4, id);
            pstmt.executeUpdate();
        }
    }

    private int deactivateRemovedDocuments(String collection, Set<String> seenPaths) throws SQLException {
        int removed = 0;
        try (var pstmt = db.prepareStatement(
                "SELECT id, path FROM documents WHERE collection = ? AND active = 1")) {
            pstmt.setString(1, collection);
            try (var rs = pstmt.executeQuery()) {
                var toRemove = new ArrayList<Long>();
                while (rs.next()) {
                    if (!seenPaths.contains(rs.getString("path"))) {
                        toRemove.add(rs.getLong("id"));
                    }
                }
                if (!toRemove.isEmpty()) {
                    try (var upd = db.prepareStatement(
                            "UPDATE documents SET active = 0 WHERE id = ?")) {
                        for (long id : toRemove) {
                            upd.setLong(1, id);
                            upd.executeUpdate();
                            removed++;
                        }
                    }
                }
            }
        }
        return removed;
    }

    private void cleanupOrphanedContent() throws SQLException {
        try (var stmt = db.createStatement()) {
            int deleted = stmt.executeUpdate("""
                    DELETE FROM content WHERE hash NOT IN (
                        SELECT DISTINCT hash FROM documents WHERE active = 1
                    )
                    """);
            if (deleted > 0) {
                log.info("清理孤儿 content: {} 条", deleted);
            }
        }
    }

    /**
     * 插入或更新集合配置。
     *
     * @param name            集合名
     * @param path            绝对路径
     * @param pattern         glob 模式
     * @param ignorePatterns  排除模式（逗号分隔，可为 null）
     * @param includeByDefault 是否默认包含在查询中
     * @param updateCommand   更新命令（可为 null）
     * @param context         上下文（可为 null）
     */
    public void upsertCollection(String name, String path, String pattern,
                                  String ignorePatterns, boolean includeByDefault,
                                  String updateCommand, String context) throws SQLException {
        try (var pstmt = db.prepareStatement("""
                INSERT OR REPLACE INTO store_collections
                    (name, path, pattern, ignore_patterns, include_by_default, update_command, context)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """)) {
            pstmt.setString(1, name);
            pstmt.setString(2, path);
            pstmt.setString(3, pattern);
            pstmt.setString(4, ignorePatterns);
            pstmt.setInt(5, includeByDefault ? 1 : 0);
            pstmt.setString(6, updateCommand);
            pstmt.setString(7, context);
            pstmt.executeUpdate();
        }
    }

    private void upsertCollection(String name, String path, String pattern) throws SQLException {
        upsertCollection(name, path, pattern, null, true, null, null);
    }

    private void executeSql(String sql) throws SQLException {
        try (var stmt = db.createStatement()) {
            stmt.execute(sql);
        }
    }

    // ─── 上下文管理 ────────────────────────────────────

    /**
     * 添加/更新路径级上下文描述。
     * @see <a href="qmd:src/store.ts:1165">QMD updateStoreContext</a>
     */
    public void addContext(String collection, String path, String context) {
        try (var pstmt = db.prepareStatement(
                "INSERT OR REPLACE INTO store_config(key, value) VALUES(?, ?)")) {
            pstmt.setString(1, "ctx:" + collection + ":" + path);
            pstmt.setString(2, context);
            pstmt.executeUpdate();
            log.info("上下文已添加: {}/{} → {}", collection, path,
                    context.length() > 50 ? context.substring(0, 50) + "..." : context);
        } catch (SQLException e) {
            throw new StoreException("添加上下文失败", e);
        }
    }

    /** 设置全局上下文（所有集合共享） */
    public void setGlobalContext(String context) {
        try (var pstmt = db.prepareStatement(
                "INSERT OR REPLACE INTO store_config(key, value) VALUES('global_context', ?)")) {
            pstmt.setString(1, context);
            pstmt.executeUpdate();
        } catch (SQLException e) {
            throw new StoreException("设置全局上下文失败", e);
        }
    }

    /** 获取全局上下文 */
    public String getGlobalContext() {
        return getConfigValue("global_context");
    }

    /** 列出所有上下文 */
    public List<ContextEntry> listContexts() {
        var results = new ArrayList<ContextEntry>();
        try (var pstmt = db.prepareStatement(
                "SELECT key, value FROM store_config WHERE key LIKE 'ctx:%' OR key = 'global_context'")) {
            try (var rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    String key = rs.getString("key");
                    String value = rs.getString("value");
                    if ("global_context".equals(key)) {
                        results.add(new ContextEntry("/", "/", value));
                    } else {
                        // ctx:collection:path → 解析
                        String rest = key.substring(4); // 去掉 "ctx:"
                        int colon = rest.indexOf(':');
                        if (colon > 0) {
                            results.add(new ContextEntry(
                                    rest.substring(0, colon),
                                    rest.substring(colon + 1),
                                    value));
                        }
                    }
                }
            }
        } catch (SQLException e) {
            throw new StoreException("列出上下文失败", e);
        }
        return results;
    }

    /** 上下文条目 record */
    public record ContextEntry(String collection, String path, String context) {}

    /** 删除上下文 */
    public boolean removeContext(String collection, String path) {
        try (var pstmt = db.prepareStatement(
                "DELETE FROM store_config WHERE key = ?")) {
            pstmt.setString(1, "ctx:" + collection + ":" + path);
            return pstmt.executeUpdate() > 0;
        } catch (SQLException e) {
            throw new StoreException("删除上下文失败", e);
        }
    }

    /**
     * 查找路径的最佳上下文（最长前缀匹配）。
     * @see <a href="qmd:src/collections.ts:477">QMD findContextForPath</a>
     */
    public String findContextForPath(String collection, String path) {
        // 全局上下文作为基础
        String global = getGlobalContext();
        String best = global != null ? global : "";

        // 查找最长前缀匹配
        var contexts = listContexts();
        for (var ctx : contexts) {
            if (ctx.collection().equals(collection) && !"/".equals(ctx.path())) {
                if (path.startsWith(ctx.path()) || ctx.path().equals("/")) {
                    if (ctx.path().length() > (best.equals(global != null ? global : "") ? 0 : best.length())) {
                        best = ctx.context();
                    }
                }
            }
        }
        return best.isEmpty() ? null : best;
    }

    private String getConfigValue(String key) {
        try (var pstmt = db.prepareStatement("SELECT value FROM store_config WHERE key = ?")) {
            pstmt.setString(1, key);
            try (var rs = pstmt.executeQuery()) {
                return rs.next() ? rs.getString("value") : null;
            }
        } catch (SQLException e) {
            return null;
        }
    }

    // ─── 异常 ──────────────────────────────────────────

    /**
     * 存储层运行时异常。
     */
    public static class StoreException extends RuntimeException {
        public StoreException(String message) { super(message); }
        public StoreException(String message, Throwable cause) { super(message, cause); }
    }
}
