package dev.mini.qmd.chunk;

/**
 * 分块参数常量
 * <p>
 * 控制文档切分的行为参数。分块质量直接决定搜索质量：
 * chunk 太大 → 嵌入被稀释，搜索精度下降；
 * chunk 太小 → 丢失上下文，语义不完整。
 * <p>
 * 数值来自 QMD store.ts，经过生产验证。
 *
 * @see <a href="qmd:src/store.ts:60-67">QMD CHUNK_* constants</a>
 */
public final class ChunkParams {

    // ─── Token 级参数（核心） ─────────────────────────

    /** 每个 chunk 的目标 token 数 — 900 token ≈ 一页 A4 */
    // @see qmd:src/store.ts:60 CHUNK_SIZE_TOKENS
    public static final int CHUNK_SIZE_TOKENS = 900;

    /** chunk 间重叠 token 数 — 15% overlap 防止语义在边界处断裂 */
    // @see qmd:src/store.ts:61 CHUNK_OVERLAP_TOKENS
    public static final int CHUNK_OVERLAP_TOKENS = (int) Math.floor(CHUNK_SIZE_TOKENS * 0.15);

    /** 回溯搜索窗口（token 数）— 在 target 前多远的范围内找最佳切分点 */
    // @see qmd:src/store.ts:66 CHUNK_WINDOW_TOKENS
    public static final int CHUNK_WINDOW_TOKENS = 200;

    // ─── 字符级参数（实际计算用） ──────────────────────

    /**
     * 每 token 平均字符数（首次估算用 3，校准后用 4）
     * <p>
     * QMD 用两遍策略：第一遍用 3 估算切分位置，tokenize 后校准实际比例。
     * mini-qmd 简化版先用 4（保守值，chunk 偏小好过偏大）。
     */
    public static final int AVG_CHARS_PER_TOKEN = 4;

    /** chunk 目标字符数 = 900 × 4 = 3600 */
    public static final int CHUNK_SIZE_CHARS = CHUNK_SIZE_TOKENS * AVG_CHARS_PER_TOKEN;

    /** chunk 重叠字符数 = 135 × 4 = 540 */
    public static final int CHUNK_OVERLAP_CHARS = CHUNK_OVERLAP_TOKENS * AVG_CHARS_PER_TOKEN;

    /** 回溯搜索窗口字符数 = 200 × 4 = 800 */
    public static final int CHUNK_WINDOW_CHARS = CHUNK_WINDOW_TOKENS * AVG_CHARS_PER_TOKEN;

    // ─── 衰减因子 ──────────────────────────────────────

    /**
     * 距离衰减因子 — 控制窗口边缘的断点得分衰减程度。
     * <p>
     * 0.7 = 窗口边缘得分降至 30%。平方衰减使得：
     * <ul>
     *   <li>距 target 25% 处：multiplier ≈ 0.956（几乎不衰减）</li>
     *   <li>距 target 50% 处：multiplier ≈ 0.825</li>
     *   <li>距 target 75% 处：multiplier ≈ 0.606</li>
     *   <li>窗口边缘 100%：multiplier = 0.3</li>
     * </ul>
     * 这意味着远处的 H1（100 分）仍可击败近处的空行（20 分）。
     */
    public static final double DECAY_FACTOR = 0.7;

    private ChunkParams() {}
}
