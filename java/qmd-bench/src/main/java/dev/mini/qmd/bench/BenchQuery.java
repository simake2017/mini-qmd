package dev.mini.qmd.bench;

import java.util.List;

/**
 * 评测查询 — 包含查询文本和期望的相关文档列表。
 *
 * @param query            查询文本
 * @param relevantDocs     相关文档路径列表（按相关性降序）
 * @param queryType        查询类型（keyword/semantic/hybrid）
 */
public record BenchQuery(
        String query,
        List<String> relevantDocs,
        String queryType
) {
    public BenchQuery(String query, List<String> relevantDocs) {
        this(query, relevantDocs, "hybrid");
    }
}
