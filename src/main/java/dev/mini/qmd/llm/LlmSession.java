package dev.mini.qmd.llm;

/**
 * LLM 能力接口 — 嵌入、生成、重排的统一抽象。
 * <p>
 * 解耦业务逻辑和具体 LLM 后端（llama.cpp / Ollama / 云端 API）。
 * 生产环境通过 Panama FFM 调用 llama.cpp，测试环境用 MockLlmSession。
 * <p>
 * 设计原则：
 * <ul>
 *   <li>所有方法返回不可变结果（record）</li>
 *   <li>不持有模型状态 — 状态管理交给 {@link LlmSessionManager}</li>
 *   <li>线程安全 — 可被多个虚拟线程并发调用</li>
 * </ul>
 *
 * @see LlmSessionManager 会话生命周期管理
 * @see MockLlmSession 测试用模拟实现
 */
public interface LlmSession extends AutoCloseable {

    /**
     * 单文本嵌入 — 将文本映射到高维向量。
     *
     * @param text  输入文本
     * @param isQuery true = 查询文本（加 task prefix），false = 文档文本
     * @return 嵌入结果（向量 + 模型名）
     */
    EmbeddingResult embed(String text, boolean isQuery);

    /**
     * 批量嵌入 — 一次处理多个文本，利用并行 context 加速。
     *
     * @param texts   文本列表
     * @param isQuery true = 查询，false = 文档
     * @return 与输入等长的嵌入结果列表
     */
    java.util.List<EmbeddingResult> embedBatch(java.util.List<String> texts, boolean isQuery);

    /**
     * 查询扩展 — 用生成模型将自然语言查询扩展为 lex/vec/hyde 变体。
     *
     * @param query 用户原始查询
     * @return 扩展后的查询列表
     */
    java.util.List<ExpandedQuery> expandQuery(String query);

    /**
     * 重排序 — 用 reranker 模型对候选文档精排。
     *
     * @param query     查询
     * @param documents 候选文档文本列表
     * @return 重排结果（分数 + 排序后的文档索引）
     */
    RerankResult rerank(String query, java.util.List<String> documents);

    /**
     * 获取嵌入向量的维度（如 768, 384）。
     */
    int embeddingDimension();

    /**
     * 会话是否仍然有效。
     */
    boolean isValid();

    @Override
    void close();
}
