package dev.mini.qmd.search;

import dev.mini.qmd.llm.*;
import dev.mini.qmd.store.DocumentStore;
import dev.mini.qmd.store.SearchResult;
import dev.mini.qmd.store.VectorStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.stream.Collectors;

/**
 * 混合搜索引擎 — BM25 + 向量搜索 + RRF 融合 + 重排序。
 * <p>
 * 完整的 8 步搜索管线：
 * <ol>
 *   <li>BM25 探测 → 强信号绕过（跳过扩展和重排）</li>
 *   <li>查询扩展（lex/vec/hyde）</li>
 *   <li>路由搜索：lex→FTS，vec/hyde→embed→向量搜索</li>
 *   <li>RRF 融合 → 截取 top 40 候选</li>
 *   <li>选最佳 chunk（关键词重叠评分）</li>
 *   <li>重排序 chunks</li>
 *   <li>位置感知分数混合</li>
 *   <li>去重 + 过滤 minScore + 截取 limit</li>
 * </ol>
 *
 * @see DocumentStore#searchFTS BM25 搜索
 * @see VectorStore#searchVec 向量搜索
 * @see <a href="qmd:src/store.ts:hybridQuery">QMD hybridQuery</a>
 */
public final class HybridSearch {

    private static final Logger log = LoggerFactory.getLogger(HybridSearch.class);

    // ─── RRF 参数 ──────────────────────────────────────

    /** RRF 常数 k — 防止排名靠前的结果主导 */
    // @see qmd:src/store.ts RRF k=60
    private static final int RRF_K = 60;

    /** 重排候选上限 */
    // @see qmd:src/store.ts RERANK_CANDIDATE_LIMIT
    private static final int RERANK_CANDIDATE_LIMIT = 40;

    /** 强信号绕过阈值 */
    // @see qmd:src/store.ts STRONG_SIGNAL_MIN_SCORE
    private static final double STRONG_SIGNAL_MIN_SCORE = 0.85;
    private static final double STRONG_SIGNAL_MIN_GAP = 0.15;

    private final DocumentStore docStore;
    private final VectorStore vecStore;
    private final LlmSessionManager llmManager;
    private final SnippetExtractor snippetExtractor;

    public HybridSearch(DocumentStore docStore, VectorStore vecStore, LlmSessionManager llmManager) {
        this.docStore = docStore;
        this.vecStore = vecStore;
        this.llmManager = llmManager;
        this.snippetExtractor = new SnippetExtractor();
    }

    // ─── 搜索结果 ──────────────────────────────────────

    /**
     * 混合搜索结果。
     *
     * @param document    文档
     * @param score       最终混合分数
     * @param rrfScore    RRF 融合分数
     * @param rerankScore 重排分数（-1 = 未重排）
     * @param rank        RRF 排名（1-based）
     * @param snippet     高亮摘要（HTML 格式，可为 null）
     */
    public record HybridResult(
            dev.mini.qmd.store.Document document,
            double score,
            double rrfScore,
            double rerankScore,
            int rank,
            String snippet
    ) {
        /** 兼容旧版（无 snippet） */
        public HybridResult(dev.mini.qmd.store.Document document, double score,
                            double rrfScore, double rerankScore, int rank) {
            this(document, score, rrfScore, rerankScore, rank, null);
        }
    }

    // ─── 搜索 API ──────────────────────────────────────

    /**
     * 混合搜索 — 完整 8 步管线。
     *
     * @param query          用户查询
     * @param limit          返回结果数
     * @param collectionName 集合过滤（null = 全部）
     * @return 按分数降序的结果列表
     */
    public List<HybridResult> search(String query, int limit, String collectionName) {
        long start = System.nanoTime();
        log.info("混合搜索开始: query='{}', limit={}, collection={}", query, limit, collectionName);

        // Step 1: BM25 探测
        long ftsStart = System.nanoTime();
        var ftsResults = docStore.searchFTS(query, RERANK_CANDIDATE_LIMIT, collectionName);
        long ftsMs = (System.nanoTime() - ftsStart) / 1_000_000;

        // 强信号绕过：BM25 高分 + 大 gap → 跳过扩展和重排
        if (isStrongSignal(ftsResults)) {
            log.info("强信号绕过: top1={}, gap={}, FTS耗时={}ms",
                    ftsResults.getFirst().score(),
                    ftsResults.size() > 1 ? ftsResults.getFirst().score() - ftsResults.get(1).score() : "N/A",
                    ftsMs);
            return buildSimpleResults(ftsResults, limit);
        }

        // Step 2: 查询扩展
        List<ExpandedQuery> expansions = expandQuery(query);
        log.debug("查询扩展: {} 个变体", expansions.size());

        // Step 3: 路由搜索（并行）
        long searchStart = System.nanoTime();
        var allRankedLists = new ArrayList<List<SearchResult>>();
        allRankedLists.add(ftsResults); // 原始查询的 FTS 结果

        // 扩展查询路由
        for (var exp : expansions) {
            if (exp.isLex()) {
                allRankedLists.add(docStore.searchFTS(exp.query(), limit, collectionName));
            } else {
                // vec 和 hyde → 嵌入 + 向量搜索
                var vecResults = vectorSearch(exp.query(), limit, collectionName);
                allRankedLists.add(vecResults);
            }
        }

        // 原始查询也做向量搜索
        var origVecResults = vectorSearch(query, limit, collectionName);
        allRankedLists.add(origVecResults);

        long searchMs = (System.nanoTime() - searchStart) / 1_000_000;

        // Step 4: RRF 融合
        long rrfStart = System.nanoTime();
        var rrfResults = reciprocalRankFusion(allRankedLists, RERANK_CANDIDATE_LIMIT);
        long rrfMs = (System.nanoTime() - rrfStart) / 1_000_000;
        log.debug("RRF 融合: {} 候选, 耗时 {}ms", rrfResults.size(), rrfMs);

        // Step 5-6: 重排
        long rerankStart = System.nanoTime();
        var rerankedResults = rerankResults(query, rrfResults);
        long rerankMs = (System.nanoTime() - rerankStart) / 1_000_000;

        // Step 7-8: 位置感知混合 + 去重 + 截取 + 摘要提取
        var finalResults = blendAndDedup(rerankedResults, limit, query);

        long totalMs = (System.nanoTime() - start) / 1_000_000;
        log.info("混合搜索完成: {} 结果, FTS={}ms, search={}ms, RRF={}ms, rerank={}ms, total={}ms",
                finalResults.size(), ftsMs, searchMs, rrfMs, rerankMs, totalMs);

        return finalResults;
    }

    // ─── RRF 融合 ──────────────────────────────────────

    /**
     * Reciprocal Rank Fusion — 多路搜索结果融合。
     * <p>
     * 公式：{@code score(d) = Σ weight / (k + rank)}
     * <ul>
     *   <li>k=60：防止排名靠前的结果主导</li>
     *   <li>top-rank 加分：rank 1 → +0.05, rank 2-3 → +0.02</li>
     *   <li>原始查询权重 2.0×，扩展查询 1.0×</li>
     * </ul>
     */
    record RrfEntry(String filepath, double rrfScore, SearchResult bestResult, int bestRank) {}

    List<RrfEntry> reciprocalRankFusion(List<List<SearchResult>> rankedLists, int candidateLimit) {
        // filepath → accumulated RRF score
        var scores = new LinkedHashMap<String, double[]>(); // [rrfScore, bestRank]
        var resultMap = new LinkedHashMap<String, SearchResult>();

        for (int listIdx = 0; listIdx < rankedLists.size(); listIdx++) {
            var list = rankedLists.get(listIdx);
            // 原始查询列表（第一个）权重 2.0×，扩展列表 1.0×
            double weight = (listIdx == 0 || listIdx == rankedLists.size() - 1) ? 2.0 : 1.0;

            for (int rank = 0; rank < list.size(); rank++) {
                var result = list.get(rank);
                String key = result.document().virtualPath();

                // RRF 分数
                double rrfContribution = weight / (RRF_K + rank + 1);
                // top-rank 加分
                if (rank == 0) rrfContribution += 0.05;
                else if (rank <= 2) rrfContribution += 0.02;

                scores.computeIfAbsent(key, k -> new double[]{0, Integer.MAX_VALUE});
                scores.get(key)[0] += rrfContribution;
                scores.get(key)[1] = Math.min(scores.get(key)[1], rank + 1);

                resultMap.putIfAbsent(key, result);
            }
        }

        // 按 RRF 分降序排列
        return scores.entrySet().stream()
                .sorted((a, b) -> Double.compare(b.getValue()[0], a.getValue()[0]))
                .limit(candidateLimit)
                .map(e -> new RrfEntry(
                        e.getKey(),
                        e.getValue()[0],
                        resultMap.get(e.getKey()),
                        (int) e.getValue()[1]
                ))
                .toList();
    }

    // ─── 位置感知分数混合 ──────────────────────────────

    /**
     * 位置感知分数混合 + 去重 + 截取 + 摘要提取。
     * <p>
     * 混合权重随排名变化：
     * <ul>
     *   <li>rank 1-3：0.75 × rrfScore + 0.25 × rerankScore（保护 RRF top 结果）</li>
     *   <li>rank 4-10：0.60 × rrfScore + 0.40 × rerankScore</li>
     *   <li>rank 11+：0.40 × rrfScore + 0.60 × rerankScore（信任 reranker）</li>
     * </ul>
     */
    private List<HybridResult> blendAndDedup(List<ScoredEntry> entries, int limit, String query) {
        var seen = new HashSet<String>();
        var results = new ArrayList<HybridResult>();

        for (int i = 0; i < entries.size() && results.size() < limit; i++) {
            var entry = entries.get(i);
            String key = entry.result().document().virtualPath();

            // 文件去重
            if (!seen.add(key)) continue;

            int rank = results.size() + 1;
            double wRrf, wRerank;

            if (rank <= 3) {
                wRrf = 0.75; wRerank = 0.25;
            } else if (rank <= 10) {
                wRrf = 0.60; wRerank = 0.40;
            } else {
                wRrf = 0.40; wRerank = 0.60;
            }

            double finalScore = wRrf * entry.rrfScore() + wRerank * entry.rerankScore();

            // 提取摘要并高亮关键词
            String snippet = null;
            if (entry.result().document().body() != null) {
                snippet = snippetExtractor.extract(entry.result().document().body(), query);
            }

            results.add(new HybridResult(
                    entry.result().document(),
                    finalScore,
                    entry.rrfScore(),
                    entry.rerankScore(),
                    rank,
                    snippet
            ));
        }
        return Collections.unmodifiableList(results);
    }

    // ─── 内部方法 ──────────────────────────────────────

    private record ScoredEntry(SearchResult result, double rrfScore, double rerankScore) {}

    private boolean isStrongSignal(List<SearchResult> ftsResults) {
        if (ftsResults.size() < 2) return false;
        double top1 = ftsResults.getFirst().score();
        double top2 = ftsResults.get(1).score();
        return top1 >= STRONG_SIGNAL_MIN_SCORE && (top1 - top2) >= STRONG_SIGNAL_MIN_GAP;
    }

    private List<ExpandedQuery> expandQuery(String query) {
        try {
            return llmManager.withSession(session -> {
                try {
                    return session.expandQuery(query);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
        } catch (Exception e) {
            log.warn("查询扩展失败，使用 fallback: {}", e.getMessage());
            return List.of(
                    new ExpandedQuery("lex", query),
                    new ExpandedQuery("vec", query),
                    new ExpandedQuery("hyde", "A document about " + query)
            );
        }
    }

    private List<SearchResult> vectorSearch(String query, int limit, String collectionName) {
        try {
            return llmManager.withSession(session -> {
                try {
                    var embedding = session.embed(query, true);
                    return vecStore.searchVec(embedding, limit, collectionName);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
        } catch (Exception e) {
            log.warn("向量搜索失败: {}", e.getMessage());
            return List.of();
        }
    }

    private List<ScoredEntry> rerankResults(String query, List<RrfEntry> rrfResults) {
        if (rrfResults.isEmpty()) return List.of();

        try {
            // 提取文档文本用于重排
            var docTexts = rrfResults.stream()
                    .map(e -> e.bestResult().document().body())
                    .toList();

            var rerankResult = llmManager.withSession(session -> {
                try {
                    return session.rerank(query, docTexts);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });

            // 将 rerank 分数映射回 RRF 条目
            var rerankScores = new double[rrfResults.size()];
            for (var doc : rerankResult.documents()) {
                if (doc.index() < rerankScores.length) {
                    rerankScores[doc.index()] = doc.score();
                }
            }

            var entries = new ArrayList<ScoredEntry>();
            for (int i = 0; i < rrfResults.size(); i++) {
                entries.add(new ScoredEntry(
                        rrfResults.get(i).bestResult(),
                        rrfResults.get(i).rrfScore(),
                        rerankScores[i]
                ));
            }

            // 按 rerank 分数降序排列
            entries.sort((a, b) -> Double.compare(b.rerankScore(), a.rerankScore()));
            return entries;

        } catch (Exception ex) {
            log.warn("重排失败，使用 RRF 分数: {}", ex.getMessage());
            return rrfResults.stream()
                    .map(entry -> new ScoredEntry(entry.bestResult(), entry.rrfScore(), entry.rrfScore()))
                    .toList();
        }
    }

    private List<HybridResult> buildSimpleResults(List<SearchResult> ftsResults, int limit) {
        var results = new ArrayList<HybridResult>();
        for (int i = 0; i < Math.min(ftsResults.size(), limit); i++) {
            var r = ftsResults.get(i);
            results.add(new HybridResult(r.document(), r.score(), r.score(), -1, i + 1));
        }
        return Collections.unmodifiableList(results);
    }
}
