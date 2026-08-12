package dev.mini.qmd.store;

/**
 * 搜索结果 — BM25 全文搜索的单条结果。
 * <p>
 * score 已归一化到 [0, 1)：0.91 = 强匹配，0.67 = 中等，0.33 = 弱。
 * 归一化公式：{@code |bm25| / (1 + |bm25|)}，单调且查询无关。
 *
 * @param document   文档记录
 * @param score      归一化分数 [0, 1)，越高越好
 * @param source     来源标记（fts = BM25 全文搜索）
 * @see <a href="qmd:src/store.ts:3567-3635">QMD searchFTS</a>
 */
public record SearchResult(
        Document document,
        double score,
        String source
) {
    /** 便捷：搜索结果的文件路径 */
    public String filepath() {
        return document.virtualPath();
    }

    /** 便捷：docid */
    public String docid() {
        return document.docid();
    }
}
