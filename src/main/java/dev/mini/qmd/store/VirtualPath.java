package dev.mini.qmd.store;

import java.util.regex.Pattern;

/**
 * 虚拟路径（qmd://collection/path）解析。
 * <p>
 * 支持格式：
 * <ul>
 *   <li>{@code qmd://collection/path/to/file.md}</li>
 *   <li>{@code qmd://collection/}（集合根）</li>
 *   <li>{@code //collection/path}（省略 qmd: 前缀）</li>
 * </ul>
 *
 * @see <a href="qmd:src/store.ts:585-700">QMD VirtualPath utilities</a>
 */
public record VirtualPath(String collection, String path) {

    private static final Pattern VIRTUAL_PATTERN = Pattern.compile(
            "^(?:qmd://|//)([^/]+)(?:/(.*))?$"
    );

    /**
     * 解析虚拟路径字符串。
     *
     * @param input 路径字符串（qmd://collection/path 或 //collection/path）
     * @return 解析结果；如果不是虚拟路径则返回 null
     */
    public static VirtualPath parse(String input) {
        if (input == null || input.isBlank()) return null;

        String trimmed = input.trim();

        // 规范化多余斜杠：qmd:////coll → qmd://coll
        if (trimmed.startsWith("qmd:")) {
            trimmed = trimmed.substring(4);
            trimmed = trimmed.replaceFirst("^/+", "");
            trimmed = "qmd://" + trimmed;
        }

        var matcher = VIRTUAL_PATTERN.matcher(trimmed);
        if (!matcher.matches()) return null;

        String collection = matcher.group(1);
        String path = matcher.group(2);
        return new VirtualPath(collection, path != null ? path : "");
    }

    /** 是否为虚拟路径 */
    public static boolean isVirtual(String input) {
        if (input == null) return false;
        String trimmed = input.trim();
        return trimmed.startsWith("qmd:") || trimmed.startsWith("//");
    }

    /** 构建虚拟路径字符串 */
    public String toUri() {
        return "qmd://" + collection + "/" + path;
    }

    /** 是否为集合根（无路径部分） */
    public boolean isRoot() {
        return path == null || path.isEmpty();
    }
}
