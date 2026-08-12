package dev.mini.qmd.search;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 搜索结果摘要提取器 — 从文档中提取匹配查询的片段并高亮关键词。
 * <p>
 * 算法：
 * <ol>
 *   <li>将查询拆分为关键词</li>
 *   <li>在文档中查找关键词出现的位置</li>
 *   <li>选择包含最多关键词的窗口（200 字符）</li>
 *   <li>高亮关键词（用 &lt;mark&gt; 标签）</li>
 * </ol>
 */
public class SnippetExtractor {

    private static final int SNIPPET_LENGTH = 200;
    private static final int CONTEXT_CHARS = 50;

    /**
     * 提取摘要并高亮关键词。
     *
     * @param document 文档全文
     * @param query    查询文本
     * @return 高亮后的摘要（HTML 格式）
     */
    public String extract(String document, String query) {
        if (document == null || document.isEmpty()) {
            return "";
        }

        // 提取关键词（简单分词：按空格和标点）
        var keywords = extractKeywords(query);
        if (keywords.isEmpty()) {
            return truncate(document, SNIPPET_LENGTH);
        }

        // 查找关键词位置
        var positions = findKeywordPositions(document, keywords);
        if (positions.isEmpty()) {
            return truncate(document, SNIPPET_LENGTH);
        }

        // 选择最佳窗口
        var window = selectBestWindow(document, positions, SNIPPET_LENGTH);

        // 高亮关键词
        return highlightKeywords(window, keywords);
    }

    /**
     * 提取关键词（简单分词）。
     */
    private List<String> extractKeywords(String query) {
        var keywords = new ArrayList<String>();
        // 按空格和常见标点分词
        String[] tokens = query.toLowerCase().split("[\\s,;.!?()\\[\\]{}]+");
        for (String token : tokens) {
            if (token.length() >= 2) { // 忽略单字符
                keywords.add(token);
            }
        }
        return keywords;
    }

    /**
     * 查找关键词在文档中的位置。
     */
    private List<KeywordPosition> findKeywordPositions(String document, List<String> keywords) {
        var positions = new ArrayList<KeywordPosition>();
        String lowerDoc = document.toLowerCase();

        for (String keyword : keywords) {
            int start = 0;
            while ((start = lowerDoc.indexOf(keyword, start)) != -1) {
                positions.add(new KeywordPosition(keyword, start, start + keyword.length()));
                start += keyword.length();
            }
        }

        // 按位置排序
        positions.sort(Comparator.comparingInt(p -> p.start));
        return positions;
    }

    /**
     * 选择包含最多关键词的窗口。
     */
    private String selectBestWindow(String document, List<KeywordPosition> positions, int windowSize) {
        if (positions.isEmpty()) {
            return truncate(document, windowSize);
        }

        // 找到关键词最密集的区域
        int bestStart = 0;
        int bestCount = 0;

        for (int i = 0; i < positions.size(); i++) {
            int windowStart = Math.max(0, positions.get(i).start - CONTEXT_CHARS);
            int windowEnd = Math.min(document.length(), windowStart + windowSize);

            int count = 0;
            for (var pos : positions) {
                if (pos.start >= windowStart && pos.end <= windowEnd) {
                    count++;
                }
            }

            if (count > bestCount) {
                bestCount = count;
                bestStart = windowStart;
            }
        }

        int end = Math.min(document.length(), bestStart + windowSize);
        String snippet = document.substring(bestStart, end);

        // 添加省略号
        if (bestStart > 0) {
            snippet = "..." + snippet;
        }
        if (end < document.length()) {
            snippet = snippet + "...";
        }

        return snippet;
    }

    /**
     * 高亮关键词（用 &lt;mark&gt; 标签）。
     */
    private String highlightKeywords(String text, List<String> keywords) {
        String result = text;
        for (String keyword : keywords) {
            // 大小写不敏感替换
            Pattern pattern = Pattern.compile(Pattern.quote(keyword), Pattern.CASE_INSENSITIVE);
            Matcher matcher = pattern.matcher(result);
            result = matcher.replaceAll("<mark>$0</mark>");
        }
        return result;
    }

    /**
     * 截断文本。
     */
    private String truncate(String text, int maxLength) {
        if (text.length() <= maxLength) {
            return text;
        }
        return text.substring(0, maxLength) + "...";
    }

    /**
     * 关键词位置记录。
     */
    private record KeywordPosition(String keyword, int start, int end) {}
}
