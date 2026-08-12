package dev.mini.qmd.bench;

import java.util.List;

/**
 * 评测结果指标。
 *
 * @param precisionAtK  P@K（前 K 个结果中的相关文档比例）
 * @param recallAtK     R@K（前 K 个结果覆盖的相关文档比例）
 * @param mrr           MRR（Mean Reciprocal Rank，第一个相关文档的排名倒数的平均值）
 * @param ndcgAtK       NDCG@K（Normalized Discounted Cumulative Gain）
 * @param avgLatencyMs  平均查询延迟（毫秒）
 * @param totalQueries  总查询数
 */
public record BenchMetrics(
        double precisionAtK,
        double recallAtK,
        double mrr,
        double ndcgAtK,
        double avgLatencyMs,
        int totalQueries
) {
    /**
     * 格式化输出。
     */
    public String summary() {
        return String.format(
                "P@10=%.3f  R@10=%.3f  MRR=%.3f  NDCG@10=%.3f  avg_latency=%.1fms  queries=%d",
                precisionAtK, recallAtK, mrr, ndcgAtK, avgLatencyMs, totalQueries
        );
    }
}
