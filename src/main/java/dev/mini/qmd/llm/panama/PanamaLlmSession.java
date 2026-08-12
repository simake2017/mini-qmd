package dev.mini.qmd.llm.panama;

import dev.mini.qmd.llm.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

/**
 * 生产级多模型 LLM 会话 — 嵌入 + 重排 + 生成。
 * <p>
 * 管理三种模型（可独立加载）：
 * <ul>
 *   <li><b>embed model</b>（embeddinggemma-300M）— 文本嵌入</li>
 *   <li><b>reranker model</b>（Qwen3-Reranker-0.6B）— 重排打分</li>
 *   <li><b>generate model</b>（qmd-query-expansion-1.7B）— 查询扩展</li>
 * </ul>
 * <p>
 * 线程安全：
 * <ul>
 *   <li>model 只读，跨线程共享</li>
 *   <li>ctx 有状态，嵌入/重排/生成各自 synchronized</li>
 *   <li>多 context 并行：embedContexts 列表支持 N 个并发嵌入</li>
 * </ul>
 */
public final class PanamaLlmSession implements LlmSession {

    private static final Logger log = LoggerFactory.getLogger(PanamaLlmSession.class);

    // ─── 模型指针 ──────────────────────────────────────
    private final MemorySegment embedModel;
    private final MemorySegment rerankerModel;   // nullable
    private final MemorySegment generateModel;   // nullable

    // ─── 上下文 ────────────────────────────────────────
    private final MemorySegment embedCtx;
    private final MemorySegment rerankerCtx;     // nullable
    private final MemorySegment generateCtx;     // nullable

    // ─── 并行嵌入上下文池 ──────────────────────────────
    private final List<MemorySegment> embedContexts;
    private final Semaphore embedSemaphore;

    private final int nEmbd;
    private final int embedCtxSize;
    private volatile boolean valid = true;

    // ─── 构造 ──────────────────────────────────────────

    private PanamaLlmSession(Builder builder) {
        LlamaNative.ensureInitialized();

        // 嵌入模型（必需）
        this.embedModel = LlamaNative.loadModel(builder.embedModelPath, builder.nGpuLayers);
        this.nEmbd = LlamaNative.getEmbeddingDimension(embedModel);
        int trainCtx = LlamaNative.getTrainContextSize(embedModel);
        this.embedCtxSize = Math.min(builder.nCtx > 0 ? builder.nCtx : 2048, trainCtx);

        this.embedCtx = LlamaNative.createContext(
                embedModel, embedCtxSize, builder.nThreads,
                LlamaNative.POOLING_MEAN, true);

        // 并行嵌入上下文池
        this.embedContexts = new ArrayList<>();
        this.embedContexts.add(embedCtx); // 第一个就是主 ctx
        for (int i = 1; i < builder.parallelEmbedContexts; i++) {
            embedContexts.add(LlamaNative.createContext(
                    embedModel, embedCtxSize, builder.nThreads,
                    LlamaNative.POOLING_MEAN, true));
        }
        this.embedSemaphore = new Semaphore(embedContexts.size());

        // Reranker 模型（可选）
        if (builder.rerankerModelPath != null) {
            this.rerankerModel = LlamaNative.loadModel(builder.rerankerModelPath, builder.nGpuLayers);
            this.rerankerCtx = LlamaNative.createContext(
                    rerankerModel, 4096, builder.nThreads,
                    LlamaNative.POOLING_NONE, false);
        } else {
            this.rerankerModel = null;
            this.rerankerCtx = null;
        }

        // 生成模型（可选）
        if (builder.generateModelPath != null) {
            this.generateModel = LlamaNative.loadModel(builder.generateModelPath, builder.nGpuLayers);
            this.generateCtx = LlamaNative.createContext(
                    generateModel, 2048, builder.nThreads,
                    LlamaNative.POOLING_NONE, false);
        } else {
            this.generateModel = null;
            this.generateCtx = null;
        }

        log.info("PanamaLlmSession 创建: embed={} (dim={}, ctx={}), reranker={}, generate={}, parallelCtx={}",
                builder.embedModelPath, nEmbd, embedCtxSize,
                builder.rerankerModelPath != null ? "✓" : "✗",
                builder.generateModelPath != null ? "✓" : "✗",
                embedContexts.size());
    }

    // ─── Builder ───────────────────────────────────────

    public static class Builder {
        private String embedModelPath;
        private String rerankerModelPath;
        private String generateModelPath;
        private int nGpuLayers = 0;
        private int nThreads = 0;
        private int nCtx = 2048;
        private int parallelEmbedContexts = 1;

        public Builder embedModel(String path) { this.embedModelPath = path; return this; }
        public Builder rerankerModel(String path) { this.rerankerModelPath = path; return this; }
        public Builder generateModel(String path) { this.generateModelPath = path; return this; }
        public Builder gpuLayers(int n) { this.nGpuLayers = n; return this; }
        public Builder threads(int n) { this.nThreads = n; return this; }
        public Builder contextSize(int n) { this.nCtx = n; return this; }
        public Builder parallelEmbed(int n) { this.parallelEmbedContexts = Math.max(1, n); return this; }

        public PanamaLlmSession build() {
            if (embedModelPath == null) throw new IllegalArgumentException("embedModelPath is required");
            return new PanamaLlmSession(this);
        }
    }

    /** 便捷构造（仅嵌入模型，CPU） */
    public PanamaLlmSession(String embedModelPath) {
        this(new Builder().embedModel(embedModelPath));
    }

    // ─── LlmSession: 嵌入 ─────────────────────────────

    @Override
    public EmbeddingResult embed(String text, boolean isQuery) {
        checkValid();

        // 不对称格式化
        String formatted = isQuery
                ? "task: search result | query: " + text
                : text;

        // Token 级截断（留 4 token 给 BOS/EOS）
        int maxTokens = (embedCtxSize * 3 / 4) - 4; // 粗估 3/4 chars/token
        if (formatted.length() > maxTokens * 4) {
            formatted = LlamaNative.tokenizeAndTruncate(embedModel, formatted, maxTokens);
        }

        // 从并行上下文池获取一个 ctx
        MemorySegment ctx = acquireEmbedCtx();
        try {
            float[] vec = LlamaNative.embed(embedModel, ctx, formatted, nEmbd);
            return new EmbeddingResult(vec, "panama-embed");
        } finally {
            releaseEmbedCtx(ctx);
        }
    }

    @Override
    public List<EmbeddingResult> embedBatch(List<String> texts, boolean isQuery) {
        checkValid();
        if (embedContexts.size() <= 1) {
            // 串行
            return texts.stream().map(t -> embed(t, isQuery)).toList();
        }
        // 并行：利用多 context
        var results = new EmbeddingResult[texts.size()];
        var futures = new ArrayList<Future<?>>();
        var executor = Executors.newVirtualThreadPerTaskExecutor();

        try {
            for (int i = 0; i < texts.size(); i++) {
                final int idx = i;
                final String text = texts.get(i);
                futures.add(executor.submit(() -> {
                    results[idx] = embed(text, isQuery);
                }));
            }
            for (var f : futures) {
                try { f.get(5, TimeUnit.MINUTES); } catch (Exception e) {
                    log.warn("批量嵌入子任务失败: {}", e.getMessage());
                }
            }
        } finally {
            executor.shutdown();
        }

        var list = new ArrayList<EmbeddingResult>(texts.size());
        for (var r : results) {
            list.add(r != null ? r : new EmbeddingResult(new float[nEmbd], "failed"));
        }
        return list;
    }

    private MemorySegment acquireEmbedCtx() {
        if (embedContexts.size() == 1) return embedCtx;
        try {
            embedSemaphore.acquire();
            synchronized (embedContexts) {
                return embedContexts.removeLast();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return embedCtx;
        }
    }

    private void releaseEmbedCtx(MemorySegment ctx) {
        if (embedContexts.size() > 1 && ctx != embedCtx) {
            synchronized (embedContexts) {
                embedContexts.add(ctx);
            }
            embedSemaphore.release();
        }
    }

    // ─── LlmSession: 查询扩展 ─────────────────────────

    /**
     * Grammar 约束的查询扩展 BNF。
     * 强制 LLM 输出 lex: / vec: / hyde: 格式。
     */
    private static final String EXPAND_GRAMMAR = """
            root ::= line+
            line ::= type ": " content "\\n"
            type ::= "lex" | "vec" | "hyde"
            content ::= [^\\n]+
            """;

    @Override
    public List<ExpandedQuery> expandQuery(String query) {
        checkValid();
        if (generateModel == null || generateCtx == null) {
            return fallbackExpand(query);
        }

        String prompt = """
                Expand the following search query into multiple search variants.
                For each variant, prefix with the type (lex, vec, or hyde).

                lex: keyword search terms
                vec: semantic description for embedding search
                hyde: hypothetical document that would answer the query

                Query: %s

                """.formatted(query);

        synchronized (generateCtx) {
            try {
                String generated = LlamaNative.generate(
                        generateModel, generateCtx, prompt, EXPAND_GRAMMAR,
                        600, 0.7f, 0.8f);
                return parseExpandedQueries(generated);
            } catch (Exception e) {
                log.warn("查询扩展失败，使用 fallback: {}", e.getMessage());
                return fallbackExpand(query);
            }
        }
    }

    private List<ExpandedQuery> parseExpandedQueries(String generated) {
        var results = new ArrayList<ExpandedQuery>();
        for (String line : generated.split("\n")) {
            line = line.trim();
            if (line.startsWith("lex: ")) {
                results.add(new ExpandedQuery("lex", line.substring(5).trim()));
            } else if (line.startsWith("vec: ")) {
                results.add(new ExpandedQuery("vec", line.substring(5).trim()));
            } else if (line.startsWith("hyde: ")) {
                results.add(new ExpandedQuery("hyde", line.substring(6).trim()));
            }
        }
        if (results.isEmpty()) {
            log.warn("解析扩展结果为空，使用 fallback");
            return fallbackExpand("unknown");
        }
        return results;
    }

    private List<ExpandedQuery> fallbackExpand(String query) {
        return List.of(
                new ExpandedQuery("lex", query),
                new ExpandedQuery("vec", query + " related concepts"),
                new ExpandedQuery("hyde", "A document explaining " + query)
        );
    }

    // ─── LlmSession: 重排 ─────────────────────────────

    @Override
    public RerankResult rerank(String query, List<String> documents) {
        checkValid();
        if (rerankerModel == null || rerankerCtx == null) {
            return fallbackRerank(query, documents);
        }

        var docs = new ArrayList<RerankResult.RerankDoc>();
        synchronized (rerankerCtx) {
            for (int i = 0; i < documents.size(); i++) {
                try {
                    float score = LlamaNative.rerank(rerankerModel, rerankerCtx,
                            query, documents.get(i));
                    docs.add(new RerankResult.RerankDoc(i, score));
                } catch (Exception e) {
                    log.warn("重排文档 {} 失败: {}", i, e.getMessage());
                    docs.add(new RerankResult.RerankDoc(i, 0.0));
                }
            }
        }

        docs.sort((a, b) -> Double.compare(b.score(), a.score()));
        return new RerankResult(docs);
    }

    private RerankResult fallbackRerank(String query, List<String> documents) {
        var docs = new ArrayList<RerankResult.RerankDoc>();
        String[] terms = query.toLowerCase().split("\\s+");
        for (int i = 0; i < documents.size(); i++) {
            String doc = documents.get(i).toLowerCase();
            double score = 0;
            for (String term : terms) {
                if (!term.isEmpty() && doc.contains(term)) score += 1.0;
            }
            score /= Math.max(1, terms.length);
            docs.add(new RerankResult.RerankDoc(i, score));
        }
        docs.sort((a, b) -> Double.compare(b.score(), a.score()));
        return new RerankResult(docs);
    }

    // ─── LlmSession: 元数据 ───────────────────────────

    @Override
    public int embeddingDimension() { return nEmbd; }

    @Override
    public boolean isValid() { return valid; }

    @Override
    public void close() {
        if (!valid) return;
        valid = false;

        // 释放所有嵌入上下文
        for (var ctx : embedContexts) {
            LlamaNative.freeContext(ctx);
        }
        embedContexts.clear();

        if (rerankerCtx != null) LlamaNative.freeContext(rerankerCtx);
        if (generateCtx != null) LlamaNative.freeContext(generateCtx);

        log.info("PanamaLlmSession 已关闭");
    }

    /**
     * 释放所有模型（调用者确保所有 session 已关闭）。
     */
    public void freeModels() {
        LlamaNative.freeModel(embedModel);
        if (rerankerModel != null) LlamaNative.freeModel(rerankerModel);
        if (generateModel != null) LlamaNative.freeModel(generateModel);
        log.info("所有模型已释放");
    }

    private void checkValid() {
        if (!valid) throw new IllegalStateException("会话已关闭");
    }
}
