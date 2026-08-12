package dev.mini.qmd.chunk;

/**
 * 文档中的潜在断点 — 一个可以切分的位置及其质量评分。
 * <p>
 * 断点由正则扫描产生，评分越高表示越适合在此切分。
 * 同一位置可能被多个模式命中（如 H2 同时也是换行），取最高分。
 *
 * @param pos   字符位置（从 0 开始）
 * @param score 基础评分（越高越好，H1=100, H2=90, ..., newline=1）
 * @param type  断点类型（调试用：h1, h2, h3, codeblock, hr, blank, list, numlist, newline）
 * @see Chunker#scanBreakPoints(String) 扫描产生断点
 * @see <a href="qmd:src/store.ts:95-99">QMD BreakPoint interface</a>
 */
public record BreakPoint(int pos, int score, String type) implements Comparable<BreakPoint> {

    /**
     * 按位置排序（同位置时高分优先）。
     */
    @Override
    public int compareTo(BreakPoint other) {
        int cmp = Integer.compare(this.pos, other.pos);
        return cmp != 0 ? cmp : Integer.compare(other.score, this.score);
    }
}
