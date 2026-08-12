package dev.mini.qmd.llm;

import java.util.ArrayList;
import java.util.List;

/**
 * 模拟 LLM 会话 — 用于单元测试，不依赖真实模型。
 * <p>
 * 行为：
 * <ul>
 *   <li>嵌入：根据文本内容生成确定性伪向量（hashCode → 固定向量）</li>
 *   <li>查询扩展：返回固定的 lex/vec/hyde 变体</li>
 *   <li>重排序：按文本长度与查询长度的相似度打分</li>
 * </ul>
 * <p>
 * 为什么用 mock 而不是跳过：保证搜索管线的逻辑正确性可以在无 GPU 环境下验证。
 */
public final class MockLlmSession implements LlmSession {

    private static final int MOCK_DIMENSION = 8;
    private boolean valid = true;

    @Override
    public EmbeddingResult embed(String text, boolean isQuery) {
        // 确定性伪向量：同文本 → 同向量，相似文本 → 相似向量
        float[] vec = new float[MOCK_DIMENSION];
        int hash = text.hashCode();
        for (int i = 0; i < MOCK_DIMENSION; i++) {
            vec[i] = (float) Math.sin(hash + i * 0.7) * 0.5f;
        }
        // L2 归一化 → 单位向量
        float norm = 0;
        for (float v : vec) norm += v * v;
        norm = (float) Math.sqrt(norm);
        if (norm > 0) for (int i = 0; i < vec.length; i++) vec[i] /= norm;

        return new EmbeddingResult(vec, "mock-embed-v1");
    }

    @Override
    public List<EmbeddingResult> embedBatch(List<String> texts, boolean isQuery) {
        return texts.stream().map(t -> embed(t, isQuery)).toList();
    }

    @Override
    public List<ExpandedQuery> expandQuery(String query) {
        return List.of(
                new ExpandedQuery("lex", query),
                new ExpandedQuery("vec", query + " related concepts"),
                new ExpandedQuery("hyde", "A document explaining " + query)
        );
    }

    @Override
    public RerankResult rerank(String query, List<String> documents) {
        // 模拟重排：按 query 词在文档中出现的次数打分
        var docs = new ArrayList<RerankResult.RerankDoc>();
        String[] queryTerms = query.toLowerCase().split("\\s+");

        for (int i = 0; i < documents.size(); i++) {
            String doc = documents.get(i).toLowerCase();
            double score = 0;
            for (String term : queryTerms) {
                if (doc.contains(term)) score += 1.0;
            }
            score /= Math.max(1, queryTerms.length);
            docs.add(new RerankResult.RerankDoc(i, score));
        }

        // 按分数降序
        docs.sort((a, b) -> Double.compare(b.score(), a.score()));
        return new RerankResult(docs);
    }

    @Override
    public int embeddingDimension() {
        return MOCK_DIMENSION;
    }

    @Override
    public boolean isValid() {
        return valid;
    }

    @Override
    public void close() {
        valid = false;
    }
}
