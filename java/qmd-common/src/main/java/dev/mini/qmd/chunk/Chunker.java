package dev.mini.qmd.chunk;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 文档分块引擎 — RAG 管线的第一步。
 * <p>
 * 分块质量直接决定下游搜索质量。核心算法：
 * <ol>
 *   <li>扫描断点：用正则找到所有可切分位置，按 heading &gt; codeblock &gt; hr &gt; blank &gt; list 评分</li>
 *   <li>识别代码围栏：``` 之间的区域不可切分</li>
 *   <li>贪心切块：从位置 0 开始，每块在 [target - window, target] 窗口内选最高分断点</li>
 *   <li>平方距离衰减：远处的高分断点（如 H1）仍可击败近处的低分断点（如空行）</li>
 * </ol>
 * <p>
 * 对照 QMD {@code src/store.ts} 的 {@code scanBreakPoints / findCodeFences / findBestCutoff /
 * chunkDocumentWithBreakPoints}。mini-qmd 简化了 token 精确分块（chunkDocumentByTokens），
 * 仅保留字符级分块——因为嵌入模型的 tokenizer 在 Java 端不易获取。
 *
 * @see ChunkParams 分块参数常量
 * @see BreakPoint 断点数据
 * @see CodeFenceRegion 代码围栏区域
 * @see <a href="qmd:src/store.ts:90-326">QMD chunking functions</a>
 */
public final class Chunker {

    private static final Logger log = LoggerFactory.getLogger(Chunker.class);

    // ─── 断点评分表 ────────────────────────────────────
    // @see qmd:src/store.ts:116-129 BREAK_PATTERNS
    // 顺序：高分模式在前，同位置取最高分

    /**
     * 断点模式注册表 — [正则, 评分, 类型名]。
     * <p>
     * 评分设计意图：heading 之间分差 10 分，确保 H1 永远优于 H2，H2 永远优于 H3。
     * codeblock(80) = H3 级别，因为代码块边界和三级标题一样重要。
     * blank(20) 是段落间空行，比列表项(5)高得多——段落是更自然的切分点。
     */
    private static final List<BreakPattern> BREAK_PATTERNS = List.of(
            new BreakPattern(Pattern.compile("\n#(?!#)"),        100, "h1"),
            new BreakPattern(Pattern.compile("\n##(?!#)"),       90, "h2"),
            new BreakPattern(Pattern.compile("\n###(?!#)"),      80, "h3"),
            new BreakPattern(Pattern.compile("\n####(?!#)"),     70, "h4"),
            new BreakPattern(Pattern.compile("\n#####(?!#)"),    60, "h5"),
            new BreakPattern(Pattern.compile("\n######(?!#)"),   50, "h6"),
            new BreakPattern(Pattern.compile("\n```"),           80, "codeblock"),
            new BreakPattern(Pattern.compile("\n(?:---|\\*\\*\\*|___)\\s*\n"), 60, "hr"),
            new BreakPattern(Pattern.compile("\n\n+"),           20, "blank"),
            new BreakPattern(Pattern.compile("\n[-*]\\s"),        5, "list"),
            new BreakPattern(Pattern.compile("\n\\d+\\.\\s"),     5, "numlist"),
            new BreakPattern(Pattern.compile("\n"),               1, "newline")
    );

    /** 代码围栏标记模式 */
    private static final Pattern CODE_FENCE_PATTERN = Pattern.compile("\n```");

    // ─── 公共 API ──────────────────────────────────────

    /**
     * 文档分块（一键式）— 扫描断点 + 围栏 → 切块。
     * <p>
     * 短文档（≤ maxChars）直接返回单块，不做任何切分。
     *
     * @param content 文档全文
     * @return 分块列表（有序，pos 递增）
     */
    public List<Chunk> chunkDocument(String content) {
        return chunkDocument(content, null, "regex");
    }

    /**
     * 文档分块（auto 策略：代码文件用 AST，其他用 regex）。
     *
     * @param content  文档全文
     * @param filename 文件名（用于语言检测，可为 null）
     * @param strategy 分块策略（"regex" 或 "auto"）
     * @return 分块列表
     */
    public List<Chunk> chunkDocument(String content, String filename, String strategy) {
        return chunkDocument(content, filename, strategy,
                ChunkParams.CHUNK_SIZE_CHARS,
                ChunkParams.CHUNK_OVERLAP_CHARS,
                ChunkParams.CHUNK_WINDOW_CHARS);
    }

    /**
     * 文档分块（完整参数）。
     *
     * @param content      文档全文
     * @param filename     文件名（用于语言检测，可为 null）
     * @param strategy     分块策略（"regex" 或 "auto"）
     * @param maxChars     每块最大字符数
     * @param overlapChars 相邻块重叠字符数
     * @param windowChars  回溯搜索窗口字符数
     * @return 分块列表
     */
    public List<Chunk> chunkDocument(String content, String filename, String strategy,
                                      int maxChars, int overlapChars, int windowChars) {
        // Auto strategy: use AST for code files
        if ("auto".equals(strategy) && filename != null) {
            String language = dev.mini.qmd.chunk.ast.AstChunker.detectLanguage(filename);
            if (!"unknown".equals(language)) {
                log.info("使用 AST 分块: language={}, filename={}", language, filename);
                var astChunker = new dev.mini.qmd.chunk.ast.AstChunker();
                return astChunker.chunk(content, filename, maxChars, overlapChars);
            }
        }

        // Default: regex-based chunking
        return chunkDocumentRegex(content, maxChars, overlapChars, windowChars);
    }

    /**
     * 文档分块（regex 策略，原 chunkDocument）。
     *
     * @param content      文档全文
     * @param maxChars     每块最大字符数
     * @param overlapChars 相邻块重叠字符数
     * @param windowChars  回溯搜索窗口字符数
     * @return 分块列表
     */
    private List<Chunk> chunkDocumentRegex(String content, int maxChars, int overlapChars, int windowChars) {
        if (content == null || content.isEmpty()) {
            return List.of();
        }

        // 短文档直接返回
        if (content.length() <= maxChars) {
            log.debug("文档长度 {} ≤ maxChars {}，不切分", content.length(), maxChars);
            return List.of(new Chunk(content, 0));
        }

        long start = System.nanoTime();

        var breakPoints = scanBreakPoints(content);
        var codeFences = findCodeFences(content);
        var chunks = chunkWithBreakPoints(content, breakPoints, codeFences, maxChars, overlapChars, windowChars);

        long elapsed = (System.nanoTime() - start) / 1_000_000;
        log.info("分块完成: {} 字符 → {} 块, 断点 {} 个, 围栏 {} 个, 耗时 {}ms",
                content.length(), chunks.size(), breakPoints.size(), codeFences.size(), elapsed);

        return chunks;
    }

    // ─── 断点扫描 ──────────────────────────────────────

    /**
     * 扫描文本中所有潜在断点。
     * <p>
     * 同一位置可能被多个模式命中（如 {@code \n##} 同时匹配 h2 和 newline），
     * 保留最高分。结果按位置升序排列。
     * <p>
     * 算法：对每个模式做 {@link Matcher#find()} 全扫描，用 HashMap 去重取最高分。
     * 时间复杂度 O(模式数 × 文本长度)，对于典型 markdown（&lt; 100KB）足够快。
     *
     * @param text 文档全文
     * @return 按位置排序的断点列表
     * @see <a href="qmd:src/store.ts:136-157">QMD scanBreakPoints</a>
     */
    public List<BreakPoint> scanBreakPoints(String text) {
        // pos → best break point at that position
        var seen = new HashMap<Integer, BreakPoint>();

        for (var pattern : BREAK_PATTERNS) {
            var matcher = pattern.regex.matcher(text);
            while (matcher.find()) {
                int pos = matcher.start();
                var existing = seen.get(pos);
                // 同位置取最高分 — H2(90) 击败 newline(1)
                if (existing == null || pattern.score > existing.score()) {
                    seen.put(pos, new BreakPoint(pos, pattern.score, pattern.type));
                }
            }
        }

        var result = new ArrayList<>(seen.values());
        // 按位置排序
        result.sort(Comparator.comparingInt(BreakPoint::pos));

        log.debug("扫描断点: 文本 {} 字符, 发现 {} 个断点", text.length(), result.size());
        return Collections.unmodifiableList(result);
    }

    // ─── 代码围栏检测 ──────────────────────────────────

    /**
     * 识别文本中所有代码围栏区域（``` 对）。
     * <p>
     * 围栏是成对的 ``` 标记之间的区域。未闭合的围栏延伸到文档末尾。
     * 分块时绝不在围栏内部切分，防止代码块被截断。
     *
     * @param text 文档全文
     * @return 围栏区域列表（按位置排序，互不重叠）
     * @see <a href="qmd:src/store.ts:163-185">QMD findCodeFences</a>
     */
    public List<CodeFenceRegion> findCodeFences(String text) {
        var regions = new ArrayList<CodeFenceRegion>();
        var matcher = CODE_FENCE_PATTERN.matcher(text);
        boolean inFence = false;
        int fenceStart = 0;

        while (matcher.find()) {
            if (!inFence) {
                fenceStart = matcher.start();
                inFence = true;
            } else {
                // 闭合：end = 闭标记的结束位置
                regions.add(new CodeFenceRegion(fenceStart, matcher.start() + matcher.group().length()));
                inFence = false;
            }
        }

        // 未闭合围栏 → 延伸到文档末尾
        if (inFence) {
            regions.add(new CodeFenceRegion(fenceStart, text.length()));
            log.debug("发现未闭合代码围栏，从位置 {} 延伸到文档末尾", fenceStart);
        }

        log.debug("代码围栏: 发现 {} 个区域", regions.size());
        return Collections.unmodifiableList(regions);
    }

    /**
     * 检查位置是否在任一代码围栏内部。
     * <p>
     * 线性扫描所有围栏。围栏数量通常很少（&lt; 50），线性扫描足够。
     * 如果围栏很多可以改用二分查找，但目前不需要。
     */
    public static boolean isInsideCodeFence(int pos, List<CodeFenceRegion> fences) {
        for (var fence : fences) {
            if (fence.contains(pos)) return true;
        }
        return false;
    }

    // ─── 最佳切分点选择 ────────────────────────────────

    /**
     * 在搜索窗口内找最佳切分位置。
     * <p>
     * 核心算法：从 targetPos 向前回溯 windowChars 范围，对每个断点施加
     * <b>平方距离衰减</b>，选出最终得分最高的位置。
     * <p>
     * 为什么用平方衰减而不是线性衰减：
     * <ul>
     *   <li>线性衰减：窗口边缘得分降至 30%，H1(100×0.3=30) 勉强击败 blank(20)</li>
     *   <li>平方衰减：窗口 75% 处 multiplier=0.606，H1(100×0.606=60.6) 轻松击败 blank(20)</li>
     * </ul>
     * 效果：远处的 heading 仍能胜出，避免在 heading 附近产生不自然的切分。
     *
     * @param breakPoints  预扫描的断点列表（已排序）
     * @param targetPos    理想切分位置（如 charPos + maxChars）
     * @param windowChars  回溯窗口大小
     * @param decayFactor  衰减因子（0.7 = 边缘降至 30%）
     * @param codeFences   代码围栏区域（内部断点被跳过）
     * @return 最佳切分位置；若无合适断点则返回 targetPos
     * @see <a href="qmd:src/store.ts:207-243">QMD findBestCutoff</a>
     */
    public int findBestCutoff(List<BreakPoint> breakPoints,
                              int targetPos,
                              int windowChars,
                              double decayFactor,
                              List<CodeFenceRegion> codeFences) {
        int windowStart = targetPos - windowChars;
        double bestScore = -1;
        int bestPos = targetPos;

        for (var bp : breakPoints) {
            // 断点按位置排序，窗口前的跳过
            if (bp.pos() < windowStart) continue;
            // 超过 target 的停止（sorted → 后面的更远）
            if (bp.pos() > targetPos) break;

            // 围栏内的断点不可用 — 不能在代码块中间切
            if (isInsideCodeFence(bp.pos(), codeFences)) continue;

            int distance = targetPos - bp.pos();
            // 平方距离衰减：gentle early, steep late
            // @see qmd:src/store.ts:232-233
            double normalizedDist = (double) distance / windowChars;
            double multiplier = 1.0 - (normalizedDist * normalizedDist) * decayFactor;
            double finalScore = bp.score() * multiplier;

            log.trace("断点评估: pos={}, type={}, score={}, dist={}, mult={:.3f}, final={:.2f}",
                    bp.pos(), bp.type(), bp.score(), distance, multiplier, finalScore);

            if (finalScore > bestScore) {
                bestScore = finalScore;
                bestPos = bp.pos();
            }
        }

        log.debug("最佳切分: target={}, best={}, score={:.1f}", targetPos, bestPos, bestScore);
        return bestPos;
    }

    /**
     * 使用默认参数的 findBestCutoff 便捷方法。
     */
    public int findBestCutoff(List<BreakPoint> breakPoints, int targetPos, List<CodeFenceRegion> codeFences) {
        return findBestCutoff(breakPoints, targetPos,
                ChunkParams.CHUNK_WINDOW_CHARS, ChunkParams.DECAY_FACTOR, codeFences);
    }

    // ─── 核心分块算法 ──────────────────────────────────

    /**
     * 基于断点的贪心分块。
     * <p>
     * 算法流程：
     * <ol>
     *   <li>从 charPos=0 开始</li>
     *   <li>计算 targetEndPos = charPos + maxChars</li>
     *   <li>在 [target - window, target] 窗口内找最佳断点作为实际 endPos</li>
     *   <li>切出 [charPos, endPos) 作为一个 chunk</li>
     *   <li>charPos = endPos - overlap（重叠 15%）</li>
     *   <li>防死循环：如果 charPos ≤ 上一块的起始位置，强制 charPos = endPos</li>
     *   <li>重复直到 charPos ≥ content.length()</li>
     * </ol>
     *
     * @param content      文档全文
     * @param breakPoints  预扫描断点
     * @param codeFences   代码围栏区域
     * @param maxChars     每块最大字符数
     * @param overlapChars 相邻块重叠字符数
     * @param windowChars  回溯搜索窗口
     * @return 分块列表
     * @see <a href="qmd:src/store.ts:276-326">QMD chunkDocumentWithBreakPoints</a>
     */
    public List<Chunk> chunkWithBreakPoints(String content,
                                            List<BreakPoint> breakPoints,
                                            List<CodeFenceRegion> codeFences,
                                            int maxChars,
                                            int overlapChars,
                                            int windowChars) {
        if (content.length() <= maxChars) {
            return List.of(new Chunk(content, 0));
        }

        var chunks = new ArrayList<Chunk>();
        int charPos = 0;

        while (charPos < content.length()) {
            int targetEndPos = Math.min(charPos + maxChars, content.length());
            int endPos = targetEndPos;

            // 非末尾块：在窗口内找最佳切分点
            if (endPos < content.length()) {
                int bestCutoff = findBestCutoff(breakPoints, targetEndPos, windowChars,
                        ChunkParams.DECAY_FACTOR, codeFences);
                // 断点必须在当前块范围内
                if (bestCutoff > charPos && bestCutoff <= targetEndPos) {
                    endPos = bestCutoff;
                }
            }

            // 防御：如果 endPos 没有前进（无合适断点），强制按 maxChars 切
            if (endPos <= charPos) {
                endPos = Math.min(charPos + maxChars, content.length());
            }

            chunks.add(new Chunk(content.substring(charPos, endPos), charPos));

            if (endPos >= content.length()) {
                break;
            }

            // 下一个 chunk 从 endPos - overlap 开始（重叠 15%）
            int nextPos = endPos - overlapChars;
            // 防死循环：nextPos 必须超过上一块的起始位置
            int lastChunkPos = chunks.getLast().pos();
            if (nextPos <= lastChunkPos) {
                nextPos = endPos;
            }
            charPos = nextPos;
        }

        return Collections.unmodifiableList(chunks);
    }

    // ─── 断点合并（为 AST 分块预留） ──────────────────

    /**
     * 合并两组断点（如 regex + AST），同位置取最高分。
     * <p>
     * 用于后续 AST 分块扩展：tree-sitter 产出的断点与 regex 断点合并。
     *
     * @param a 第一组断点
     * @param b 第二组断点
     * @return 合并后的断点列表（按位置排序）
     * @see <a href="qmd:src/store.ts:255-270">QMD mergeBreakPoints</a>
     */
    public static List<BreakPoint> mergeBreakPoints(List<BreakPoint> a, List<BreakPoint> b) {
        var seen = new HashMap<Integer, BreakPoint>();
        for (var bp : a) {
            var existing = seen.get(bp.pos());
            if (existing == null || bp.score() > existing.score()) {
                seen.put(bp.pos(), bp);
            }
        }
        for (var bp : b) {
            var existing = seen.get(bp.pos());
            if (existing == null || bp.score() > existing.score()) {
                seen.put(bp.pos(), bp);
            }
        }
        var result = new ArrayList<>(seen.values());
        result.sort(Comparator.comparingInt(BreakPoint::pos));
        return Collections.unmodifiableList(result);
    }

    // ─── 内部类型 ──────────────────────────────────────

    /**
     * 断点模式定义 — 正则 + 评分 + 类型名。
     */
    private record BreakPattern(Pattern regex, int score, String type) {}
}
