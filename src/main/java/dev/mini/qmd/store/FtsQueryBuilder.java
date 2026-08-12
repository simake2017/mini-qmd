package dev.mini.qmd.store;

import dev.mini.qmd.chunk.CjkNormalizer;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * FTS5 查询构建器 — 将用户自然查询转换为 FTS5 MATCH 语法。
 * <p>
 * 支持：
 * <ul>
 *   <li>普通词：{@code react hooks} → {@code "react"* AND "hooks"*}</li>
 *   <li>引号短语：{@code "react hooks"} → {@code "react hooks"}</li>
 *   <li>否定：{@code -deprecated} → {@code NOT "deprecated"*}</li>
 *   <li>连字符词：{@code multi-agent} → {@code "multi agent"}（短语匹配）</li>
 *   <li>CJK 字符：{@code 你好} → {@code "你 好"}（CJK 规范化后短语匹配）</li>
 * </ul>
 * <p>
 * 对照 QMD {@code buildFTS5Query}。
 *
 * @see <a href="qmd:src/store.ts:3433-3541">QMD buildFTS5Query</a>
 */
public final class FtsQueryBuilder {

    /** 连字符 token 检测：multi-agent, DEC-0054, gpt-4 */
    private static final Pattern HYPHENATED = Pattern.compile("^[\\w]+-[\\w][\\w-]*$");

    /** 点分 token 检测：2026.4.10, v1.2.3 */
    private static final Pattern DOTTED = Pattern.compile("^[\\w]+\\.[\\w][\\w.]*$");

    /**
     * 构建 FTS5 查询字符串。
     *
     * @param query 用户输入的查询
     * @return FTS5 MATCH 语法字符串；若查询为空或无效则返回 null
     */
    public static String build(String query) {
        if (query == null || query.isBlank()) return null;

        var positive = new ArrayList<String>();
        var negative = new ArrayList<String>();

        String s = query.trim();
        int i = 0;

        while (i < s.length()) {
            // 跳过空白
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
            if (i >= s.length()) break;

            // 否定前缀
            boolean negated = s.charAt(i) == '-';
            if (negated) i++;

            if (i >= s.length()) break;

            // 引号短语
            if (s.charAt(i) == '"') {
                int start = i + 1;
                i++;
                while (i < s.length() && s.charAt(i) != '"') i++;
                String phrase = s.substring(start, i).trim();
                if (i < s.length()) i++; // skip closing quote

                if (!phrase.isEmpty()) {
                    String sanitized = sanitizePhrase(phrase);
                    if (!sanitized.isEmpty()) {
                        String ftsPhrase = "\"" + sanitized + "\"";
                        (negated ? negative : positive).add(ftsPhrase);
                    }
                }
            } else {
                // 普通词（到空白或引号为止）
                int start = i;
                while (i < s.length() && !Character.isWhitespace(s.charAt(i)) && s.charAt(i) != '"') i++;
                String term = s.substring(start, i);

                if (isHyphenatedToken(term)) {
                    String sanitized = sanitizeHyphenatedTerm(term);
                    if (!sanitized.isEmpty()) {
                        (negated ? negative : positive).add("\"" + sanitized + "\"");
                    }
                } else {
                    String sanitized = sanitizeTerm(term);
                    if (!sanitized.isEmpty()) {
                        // 前缀匹配：加 * 使 "react" 匹配 "reactive"
                        (negated ? negative : positive).add("\"" + sanitized + "\"*");
                    }
                }
            }
        }

        if (positive.isEmpty()) return null; // 纯否定查询 FTS5 不支持

        String result = String.join(" AND ", positive);
        for (String neg : negative) {
            result = result + " NOT " + neg;
        }
        return result;
    }

    /**
     * 清理 FTS5 term — 去除特殊字符。
     */
    static String sanitizeTerm(String term) {
        return term.replaceAll("[^\\w]", "").toLowerCase();
    }

    /**
     * 清理短语 — CJK 规范化 + 去特殊字符。
     */
    static String sanitizePhrase(String phrase) {
        String normalized = CjkNormalizer.normalize(phrase);
        return normalized.replaceAll("\\s+", " ").trim();
    }

    /**
     * 清理连字符词 — 拆成短语。
     */
    static String sanitizeHyphenatedTerm(String term) {
        return term.replace('-', ' ').toLowerCase();
    }

    static boolean isHyphenatedToken(String term) {
        return HYPHENATED.matcher(term).matches() && term.contains("-");
    }

    private FtsQueryBuilder() {}
}
