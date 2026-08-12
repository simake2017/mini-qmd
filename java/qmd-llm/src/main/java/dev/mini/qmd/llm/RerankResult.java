package dev.mini.qmd.llm;

import java.util.List;

/**
 * 重排序结果。
 *
 * @param documents 按分数降序排列的文档结果列表
 * @see LlmSession#rerank
 */
public record RerankResult(List<RerankDoc> documents) {

    /**
     * 单文档重排结果。
     *
     * @param index 在原始输入中的索引位置
     * @param score 相关性分数（越高越好）
     */
    public record RerankDoc(int index, double score) {}
}
