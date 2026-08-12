package dev.mini.qmd.llm;

/**
 * 嵌入结果 — 文本的向量表示。
 *
 * @param embedding 浮点向量（维度由模型决定，如 embeddinggemma = 768）
 * @param model     使用的模型标识
 * @see LlmSession#embed
 */
public record EmbeddingResult(float[] embedding, String model) {

    /** 向量维度 */
    public int dimension() {
        return embedding.length;
    }
}
