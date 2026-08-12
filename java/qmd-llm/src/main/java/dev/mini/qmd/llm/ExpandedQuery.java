package dev.mini.qmd.llm;

/**
 * 查询扩展变体 — LLM 将用户查询扩展为不同类型的搜索查询。
 * <p>
 * 三种类型对应不同的搜索策略：
 * <ul>
 *   <li><b>lex</b>：关键词查询 → FTS5 BM25 搜索</li>
 *   <li><b>vec</b>：语义查询 → 嵌入后向量搜索</li>
 *   <li><b>hyde</b>：假设文档 → 先让 LLM 生成假设答案，嵌入后搜索</li>
 * </ul>
 *
 * @param type  查询类型（lex / vec / hyde）
 * @param query 扩展后的查询文本
 * @see LlmSession#expandQuery
 * @see <a href="qmd:src/store.ts:339-353">QMD ExpandedQuery</a>
 */
public record ExpandedQuery(String type, String query) {

    public boolean isLex()  { return "lex".equals(type);  }
    public boolean isVec()  { return "vec".equals(type);  }
    public boolean isHyde() { return "hyde".equals(type); }
}
