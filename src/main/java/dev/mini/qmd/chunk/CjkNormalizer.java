package dev.mini.qmd.chunk;

import java.util.regex.Pattern;

/**
 * CJK（中日韩）文本规范化工具。
 * <p>
 * FTS5 的 {@code unicode61} 分词器不理解 CJK 字符——它把 "你好世界" 当作一个 token。
 * 规范化方案：将连续的 CJK 字符逐个拆开，用空格分隔，使每个字成为独立 token。
 * <p>
 * 例：{@code "使用React开发"} → {@code " 使 用 R e a c t 开 发 "}
 * <p>
 * 这个规范化用于 FTS5 索引和搜索查询（单元 2），分块引擎本身不需要它，
 * 但提前放在 chunk 包内，因为分块后的文本在入库时需要规范化。
 *
 * @see <a href="qmd:src/store.ts:768-770">QMD normalizeCjkForFTS</a>
 */
public final class CjkNormalizer {

    /**
     * CJK 连续字符匹配模式。
     * <p>
     * 覆盖范围：CJK Unified Ideographs (4E00-9FFF) + Extension A (3400-4DBF) +
     * CJK Compatibility (F900-FAFF) + 日文假名 (3040-309F, 30A0-30FF) +
     * 韩文音节 (AC00-D7AF)。
     */
    private static final Pattern CJK_RUN_PATTERN = Pattern.compile(
            "[\\u4e00-\\u9fff\\u3400-\\u4dbf\\uf900-\\ufaff\\u3040-\\u309f\\u30a0-\\u30ff\\uac00-\\ud7af]+"
    );

    /**
     * 单个 CJK 字符检测（用于快速判断文本是否含 CJK）。
     */
    private static final Pattern CJK_CHAR_PATTERN = Pattern.compile(
            "[\\u4e00-\\u9fff\\u3400-\\u4dbf\\uf900-\\ufaff\\u3040-\\u309f\\u30a0-\\u30ff\\uac00-\\ud7af]"
    );

    /**
     * 规范化 CJK 文本供 FTS5 使用。
     * <p>
     * 连续的 CJK 字符段被逐字拆开并用空格包围。非 CJK 部分保持不变。
     * <p>
     * 例：{@code "# 使用React开发Web应用"} → {@code "#  使 用 React 开 发 Web 应 用 "}
     *
     * @param text 原始文本
     * @return 规范化后的文本
     */
    public static String normalize(String text) {
        if (text == null || text.isEmpty()) return text;

        var matcher = CJK_RUN_PATTERN.matcher(text);
        var sb = new StringBuilder(text.length() * 2);

        while (matcher.find()) {
            String run = matcher.group();
            // 将每个 CJK 字符用空格包围
            var separated = new StringBuilder();
            for (int i = 0; i < run.length(); i++) {
                if (i > 0) separated.append(' ');
                separated.append(run.charAt(i));
            }
            matcher.appendReplacement(sb, " " + separated + " ");
        }
        matcher.appendTail(sb);

        return sb.toString();
    }

    /**
     * 快速检测文本是否包含 CJK 字符。
     */
    public static boolean containsCjk(String text) {
        return text != null && CJK_CHAR_PATTERN.matcher(text).find();
    }

    private CjkNormalizer() {}
}
