package dev.mini.qmd.chunk;

/**
 * 代码围栏区域 — 两个 ``` 标记之间的区域。
 * <p>
 * 分块时绝不能在代码围栏内部切分，否则会产生语法不完整的代码块。
 * {@link Chunker#findBestCutoff} 会跳过位于围栏内的断点。
 *
 * @param start 开标记 ``` 的字符位置
 * @param end   闭标记 ``` 的字符位置（未闭合时 = 文档末尾）
 * @see Chunker#findCodeFences(String) 扫描围栏区域
 * @see <a href="qmd:src/store.ts:105-108">QMD CodeFenceRegion interface</a>
 */
public record CodeFenceRegion(int start, int end) {

    /**
     * 判断给定位置是否在围栏内部（不含边界）。
     * <p>
     * 为什么不含边界：围栏的开闭标记本身是可以切分的位置（score=80），
     * 但围栏内部的代码不能切。
     */
    public boolean contains(int pos) {
        return pos > start && pos < end;
    }
}
