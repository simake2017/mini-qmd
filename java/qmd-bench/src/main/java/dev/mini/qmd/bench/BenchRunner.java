package dev.mini.qmd.bench;

import dev.mini.qmd.search.HybridSearch;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;

/**
 * 搜索质量评测运行器。
 * <p>
 * 评测指标：
 * <ul>
 *   <li><b>P@K</b>（Precision@K）：前 K 个结果中的相关文档比例</li>
 *   <li><b>R@K</b>（Recall@K）：前 K 个结果覆盖的相关文档比例</li>
 *   <li><b>MRR</b>（Mean Reciprocal Rank）：第一个相关文档的排名倒数</li>
 *   <li><b>NDCG@K</b>：考虑排名位置的增益指标</li>
 * </ul>
 * <p>
 * 用法：
 * <pre>{@code
 * var queries = List.of(
 *     new BenchQuery("React hooks", List.of("notes/react.md", "notes/hooks.md")),
 *     new BenchQuery("Python dict", List.of("notes/python.md"))
 * );
 * var runner = new BenchRunner(hybridSearch, queries);
 * var metrics = runner.run(10);  // K=10
 * System.out.println(metrics.summary());
 * }</pre>
 */
public class BenchRunner {

    private static final Logger log = LoggerFactory.getLogger(BenchRunner.class);

    private final HybridSearch searchEngine;
    private final List<BenchQuery> queries;

    public BenchRunner(HybridSearch searchEngine, List<BenchQuery> queries) {
        this.searchEngine = searchEngine;
        this.queries = queries;
    }

    /**
     * 运行评测。
     *
     * @param k 评测截断位置（如 10 表示 P@10, R@10, NDCG@10）
     * @return 评测指标
     */
    public BenchMetrics run(int k) {
        log.info("Running benchmark: {} queries, K={}", queries.size(), k);

        double totalPrecision = 0;
        double totalRecall = 0;
        double totalRR = 0;  // reciprocal rank
        double totalNDCG = 0;
        long totalLatency = 0;

        for (var query : queries) {
            long start = System.nanoTime();
            var results = searchEngine.search(query.query(), k, null);
            long latency = (System.nanoTime() - start) / 1_000_000;
            totalLatency += latency;

            // 提取结果文件路径
            var resultFiles = results.stream()
                    .map(h -> h.document().displayPath())
                    .toList();

            // 计算指标
            var relevant = new HashSet<>(query.relevantDocs());

            totalPrecision += precisionAtK(resultFiles, relevant, k);
            totalRecall += recallAtK(resultFiles, relevant, k);
            totalRR += reciprocalRank(resultFiles, relevant);
            totalNDCG += ndcgAtK(resultFiles, query.relevantDocs(), k);

            log.debug("Query '{}': P@{}={}, R@{}={}, RR={}, NDCG@{}={}, latency={}ms",
                    query.query(), k, precisionAtK(resultFiles, relevant, k),
                    k, recallAtK(resultFiles, relevant, k),
                    reciprocalRank(resultFiles, relevant),
                    k, ndcgAtK(resultFiles, query.relevantDocs(), k),
                    latency);
        }

        int n = queries.size();
        return new BenchMetrics(
                totalPrecision / n,
                totalRecall / n,
                totalRR / n,
                totalNDCG / n,
                (double) totalLatency / n,
                n
        );
    }

    /**
     * P@K = 前 K 个结果中的相关文档数 / K
     */
    static double precisionAtK(List<String> results, Set<String> relevant, int k) {
        int hits = 0;
        int limit = Math.min(results.size(), k);
        for (int i = 0; i < limit; i++) {
            if (relevant.contains(results.get(i))) hits++;
        }
        return (double) hits / k;
    }

    /**
     * R@K = 前 K 个结果中的相关文档数 / 总相关文档数
     */
    static double recallAtK(List<String> results, Set<String> relevant, int k) {
        if (relevant.isEmpty()) return 1.0;
        int hits = 0;
        int limit = Math.min(results.size(), k);
        for (int i = 0; i < limit; i++) {
            if (relevant.contains(results.get(i))) hits++;
        }
        return (double) hits / relevant.size();
    }

    /**
     * RR = 1 / 第一个相关文档的排名
     */
    static double reciprocalRank(List<String> results, Set<String> relevant) {
        for (int i = 0; i < results.size(); i++) {
            if (relevant.contains(results.get(i))) {
                return 1.0 / (i + 1);
            }
        }
        return 0.0;
    }

    /**
     * NDCG@K = DCG@K / IDCG@K
     * <p>
     * DCG@K = Σ (2^rel_i - 1) / log2(i + 1)
     * IDCG@K = 理想排序的 DCG@K
     */
    static double ndcgAtK(List<String> results, List<String> relevantOrdered, int k) {
        if (relevantOrdered.isEmpty()) return 1.0;

        // DCG@K
        double dcg = 0;
        int limit = Math.min(results.size(), k);
        for (int i = 0; i < limit; i++) {
            int rel = relevance(results.get(i), relevantOrdered);
            dcg += (Math.pow(2, rel) - 1) / (Math.log(i + 2) / Math.log(2));
        }

        // IDCG@K（理想排序）
        double idcg = 0;
        int idealLimit = Math.min(relevantOrdered.size(), k);
        for (int i = 0; i < idealLimit; i++) {
            int rel = relevance(relevantOrdered.get(i), relevantOrdered);
            idcg += (Math.pow(2, rel) - 1) / (Math.log(i + 2) / Math.log(2));
        }

        return idcg > 0 ? dcg / idcg : 0.0;
    }

    /**
     * 计算文档的相关性等级。
     * 返回列表中排名靠前的文档获得更高的相关性分数。
     */
    private static int relevance(String doc, List<String> relevantOrdered) {
        int idx = relevantOrdered.indexOf(doc);
        if (idx < 0) return 0;
        // 前 3 个 = 2 分，其余 = 1 分
        return idx < 3 ? 2 : 1;
    }
}
