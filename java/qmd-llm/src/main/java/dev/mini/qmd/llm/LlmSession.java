package dev.mini.qmd.llm;

import java.util.ArrayList;
import java.util.List;

/**
 * LLM 会话接口 — 嵌入、重排、生成的统一抽象。
 * <p>
 * 实现：
 * - {@link IpcLlmSession} — 通过子进程调用 C++ qmd-cli（阶段 0）
 * - PanamaLlmSession — 通过 Panama FFM 直接调用 llama.cpp（阶段 1+）
 * <p>
 * 设计原则：
 * - 所有方法可抛 Exception（底层实现可能有 IO/native 错误）
 * - 向量结果由调用者管理生命周期
 * - 线程安全由实现保证（IpcLlmSession 通过进程隔离）
 */
public interface LlmSession extends AutoCloseable {

    /**
     * 嵌入单段文本。
     *
     * @param text    UTF-8 文本
     * @param isQuery true = 查询（加 task prefix），false = 文档
     * @return L2 归一化的嵌入向量
     */
    float[] embed(String text, boolean isQuery) throws Exception;

    /**
     * 批量嵌入。
     * <p>
     * 默认串行实现；高性能实现可重写为并行。
     */
    List<float[]> embedBatch(List<String> texts, boolean isQuery) throws Exception;

    /**
     * 重排单个 query-document 对。
     *
     * @param query    查询文本
     * @param document 文档文本
     * @return 相关性分数 [0, 1]
     */
    float rerank(String query, String document) throws Exception;

    /**
     * 批量重排 — 对 query 和多个 documents 打分。
     * <p>
     * 默认实现：逐个调用单对 rerank。
     * 高性能实现可重写为批量推理。
     *
     * @param query     查询文本
     * @param documents 文档文本列表
     * @return 按分数降序排列的重排结果
     */
    default RerankResult rerank(String query, List<String> documents) throws Exception {
        var docs = new ArrayList<RerankResult.RerankDoc>();
        for (int i = 0; i < documents.size(); i++) {
            float score = rerank(query, documents.get(i));
            docs.add(new RerankResult.RerankDoc(i, score));
        }
        docs.sort((a, b) -> Double.compare(b.score(), a.score()));
        return new RerankResult(docs);
    }

    /**
     * 查询扩展 — 将用户查询扩展为 lex/vec/hyde 变体。
     *
     * @param query 原始查询
     * @return 扩展后的查询列表
     */
    default List<ExpandedQuery> expandQuery(String query) throws Exception {
        // 默认 fallback：不扩展
        return List.of(
                new ExpandedQuery("lex", query),
                new ExpandedQuery("vec", query),
                new ExpandedQuery("hyde", "A document about " + query)
        );
    }

    /**
     * 文本生成（可带 grammar 约束）。
     *
     * @param prompt    提示文本
     * @param grammar   BNF grammar（null = 无约束）
     * @param maxTokens 最大生成 token 数
     * @return 生成的文本
     */
    String generate(String prompt, String grammar, int maxTokens) throws Exception;

    /**
     * 计算文本的 token 数。
     */
    int tokenCount(String text) throws Exception;

    /**
     * 会话是否仍然有效。
     */
    default boolean isValid() {
        return true;
    }

    @Override
    default void close() throws Exception {
        // 默认无资源需要释放
    }
}
