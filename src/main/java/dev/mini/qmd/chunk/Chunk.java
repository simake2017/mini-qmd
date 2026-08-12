package dev.mini.qmd.chunk;

/**
 * 一个文档分块 — 切分后的文本片段及其在原文中的起始位置。
 * <p>
 * pos 用于后续搜索时定位：搜索结果可以告诉用户"匹配在第 N 个 chunk"，
 * 也用于 embedding 的 seq 字段（同一文档的多个 chunk 按序编号）。
 *
 * @param text 分块文本内容
 * @param pos  在原文中的字符起始位置（0-based）
 * @see Chunker#chunkDocument(String) 文档切分
 * @see <a href="qmd:src/store.ts:276-326">QMD chunkDocumentWithBreakPoints</a>
 */
public record Chunk(String text, int pos) {

    /**
     * 分块的字符长度。
     */
    public int length() {
        return text.length();
    }

    /**
     * 判断分块是否为空（无实际内容）。
     */
    public boolean isEmpty() {
        return text.isBlank();
    }
}
