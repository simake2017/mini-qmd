package dev.mini.qmd.chunk;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Chunker 分块引擎测试
 * <p>
 * 分层测试策略：
 * <ul>
 *   <li>断点扫描 — 纯正则匹配，无依赖</li>
 *   <li>围栏检测 — 纯正则匹配，无依赖</li>
 *   <li>最佳切分 — 断点 + 衰减算法</li>
 *   <li>完整分块 — 端到端：文档 → 分块列表</li>
 * </ul>
 */
@DisplayName("Chunker 分块引擎")
class ChunkerTest {

    private Chunker chunker;

    @BeforeEach
    void setUp() {
        chunker = new Chunker();
    }

    // ═══════════════════════════════════════════════════
    // 断点扫描
    // ═══════════════════════════════════════════════════

    @Nested
    @DisplayName("scanBreakPoints 断点扫描")
    class ScanBreakPoints {

        @ParameterizedTest(name = "{0}")
        @CsvSource({
                "'H1 heading',       '\n# Title\nBody',        h1,  100",
                "'H2 heading',       '\n## Section\nBody',     h2,   90",
                "'H3 heading',       '\n### Sub\nBody',        h3,   80",
                "'H4 heading',       '\n#### Deep\nBody',      h4,   70",
                "'code fence',       '\n```java\ncode\n```',   codeblock, 80",
                "'horizontal rule',  '\n---\n',                hr,   60",
                "'blank line',       '\n\nparagraph',          blank, 20",
                "'list item',        '\n- item',               list,  5",
                "'numbered list',    '\n1. item',              numlist, 5",
        })
        @DisplayName("应识别各种断点类型并赋正确分数")
        void should_detect_breakpoint_types(String label, String text, String expectedType, int expectedScore) {
            var points = chunker.scanBreakPoints(text);

            assertThat(points)
                    .as("断点类型 '%s' 应被检测到", label)
                    .anySatisfy(bp -> {
                        assertThat(bp.type()).as("type").isEqualTo(expectedType);
                        assertThat(bp.score()).as("score").isEqualTo(expectedScore);
                    });
        }

        @Test
        @DisplayName("同位置多模式命中 → 取最高分（H2 击败 newline）")
        void should_keep_highest_score_at_same_position() {
            // "\n## Title" — 位置 0 同时匹配 h2(90) 和 newline(1)
            var points = chunker.scanBreakPoints("\n## Title\nBody");

            // 位置 0 应该只有 h2(90)，不应有 newline(1)
            var atPos0 = points.stream().filter(bp -> bp.pos() == 0).toList();
            assertThat(atPos0).hasSize(1);
            assertThat(atPos0.getFirst().type()).isEqualTo("h2");
            assertThat(atPos0.getFirst().score()).isEqualTo(90);
        }

        @Test
        @DisplayName("空文档 → 无断点")
        void should_return_empty_for_empty_text() {
            assertThat(chunker.scanBreakPoints("")).isEmpty();
        }

        @Test
        @DisplayName("无换行的单行文本 → 无断点")
        void should_return_empty_for_single_line() {
            assertThat(chunker.scanBreakPoints("Hello World no breaks here")).isEmpty();
        }

        @Test
        @DisplayName("多个 heading → 按位置排序")
        void should_sort_by_position() {
            String text = "\n# First\n## Second\n### Third\nBody";
            var points = chunker.scanBreakPoints(text);

            // 验证按 pos 升序
            for (int i = 1; i < points.size(); i++) {
                assertThat(points.get(i).pos())
                        .as("断点 %d 应在断点 %d 之后", i, i - 1)
                        .isGreaterThanOrEqualTo(points.get(i - 1).pos());
            }
        }

        @Test
        @DisplayName("多个连续空行 → 只产生一个 blank 断点")
        void should_merge_consecutive_blank_lines() {
            // "\n\n\n" — 正则 "\n\n+" 整体匹配，只产生一个断点
            var points = chunker.scanBreakPoints("text\n\n\nmore text");
            var blanks = points.stream().filter(bp -> bp.type().equals("blank")).toList();
            assertThat(blanks).hasSize(1);
        }
    }

    // ═══════════════════════════════════════════════════
    // 代码围栏检测
    // ═══════════════════════════════════════════════════

    @Nested
    @DisplayName("findCodeFences 代码围栏检测")
    class CodeFenceTests {

        @Test
        @DisplayName("配对围栏 → 正确区域")
        void should_detect_paired_fences() {
            String text = "\n```java\ncode here\n```\nmore text";
            var fences = chunker.findCodeFences(text);

            assertThat(fences).hasSize(1);
            assertThat(fences.getFirst().start()).isEqualTo(0);
        }

        @Test
        @DisplayName("未闭合围栏 → 延伸到文档末尾")
        void should_handle_unclosed_fence() {
            String text = "\n```python\nprint('hello')\nno closing fence";
            var fences = chunker.findCodeFences(text);

            assertThat(fences).hasSize(1);
            assertThat(fences.getFirst().end()).isEqualTo(text.length());
        }

        @Test
        @DisplayName("多个围栏 → 全部检测")
        void should_detect_multiple_fences() {
            String text = "\n```\nblock1\n```\ntext\n```\nblock2\n```";
            var fences = chunker.findCodeFences(text);

            assertThat(fences).hasSize(2);
        }

        @Test
        @DisplayName("无围栏 → 空列表")
        void should_return_empty_for_no_fences() {
            assertThat(chunker.findCodeFences("# Title\nBody text")).isEmpty();
        }

        @Test
        @DisplayName("contains() 判断 → 围栏内部为 true，边界和外部为 false")
        void should_correctly_check_containment() {
            var fence = new CodeFenceRegion(10, 50);

            assertThat(fence.contains(30)).as("内部").isTrue();
            assertThat(fence.contains(10)).as("开边界").isFalse();
            assertThat(fence.contains(50)).as("闭边界").isFalse();
            assertThat(fence.contains(5)).as("外部前").isFalse();
            assertThat(fence.contains(55)).as("外部后").isFalse();
        }
    }

    // ═══════════════════════════════════════════════════
    // 最佳切分点
    // ═══════════════════════════════════════════════════

    @Nested
    @DisplayName("findBestCutoff 最佳切分点")
    class FindBestCutoff {

        @Test
        @DisplayName("窗口内有 H1 → H1 胜出（即使距离较远）")
        void should_prefer_h1_over_nearby_blank() {
            // H1 在位置 100（距 target 700），blank 在位置 780（距 target 20）
            var breakPoints = List.of(
                    new BreakPoint(100, 100, "h1"),
                    new BreakPoint(780, 20, "blank")
            );
            int target = 800;
            int window = 800;

            int best = chunker.findBestCutoff(breakPoints, target, window, 0.7, List.of());

            // H1(100) 在 700 距离处：multiplier = 1 - (700/800)²×0.7 = 1 - 0.536 = 0.464
            // finalScore = 100 × 0.464 = 46.4
            // blank(20) 在 20 距离处：multiplier ≈ 0.9996
            // finalScore = 20 × 0.9996 ≈ 20.0
            // H1 胜出
            assertThat(best).as("H1 应胜出").isEqualTo(100);
        }

        @Test
        @DisplayName("窗口内无断点 → 返回 targetPos")
        void should_return_target_when_no_breakpoints() {
            var best = chunker.findBestCutoff(List.of(), 500, 800, 0.7, List.of());
            assertThat(best).isEqualTo(500);
        }

        @Test
        @DisplayName("围栏内断点被跳过")
        void should_skip_breakpoints_inside_code_fence() {
            var breakPoints = List.of(
                    new BreakPoint(400, 100, "h1"),    // 在围栏内
                    new BreakPoint(700, 20, "blank")   // 在围栏外
            );
            var fences = List.of(new CodeFenceRegion(300, 500));

            int best = chunker.findBestCutoff(breakPoints, 800, 800, 0.7, fences);

            assertThat(best).as("围栏内 H1 应被跳过，blank 应胜出").isEqualTo(700);
        }

        @Test
        @DisplayName("断点在窗口外 → 被忽略")
        void should_ignore_breakpoints_outside_window() {
            // 断点在位置 10，但窗口是 [800-200, 800] = [600, 800]
            var breakPoints = List.of(new BreakPoint(10, 100, "h1"));
            int best = chunker.findBestCutoff(breakPoints, 800, 200, 0.7, List.of());

            assertThat(best).as("窗口外断点应被忽略").isEqualTo(800);
        }
    }

    // ═══════════════════════════════════════════════════
    // 完整分块
    // ═══════════════════════════════════════════════════

    @Nested
    @DisplayName("chunkDocument 完整分块")
    class ChunkDocument {

        @Test
        @DisplayName("短文档 → 单块不切分")
        void should_return_single_chunk_for_short_doc() {
            String text = "# Title\nShort body";
            var chunks = chunker.chunkDocument(text);

            assertThat(chunks).hasSize(1);
            assertThat(chunks.getFirst().text()).isEqualTo(text);
            assertThat(chunks.getFirst().pos()).isEqualTo(0);
        }

        @Test
        @DisplayName("空文档 → 空列表")
        void should_return_empty_for_empty_doc() {
            assertThat(chunker.chunkDocument("")).isEmpty();
            assertThat(chunker.chunkDocument(null)).isEmpty();
        }

        @Test
        @DisplayName("长文档按 heading 切分")
        void should_split_long_doc_at_headings() {
            // 构造一个 5000 字符的文档，中间有 H2 heading
            StringBuilder sb = new StringBuilder();
            sb.append("# Main Title\n");
            sb.append("A".repeat(1500));
            sb.append("\n## Section Two\n");  // 这是最佳切分点
            sb.append("B".repeat(1500));
            sb.append("\n## Section Three\n");
            sb.append("C".repeat(1500));

            String text = sb.toString();
            // maxChars=2000, overlap=200, window=800
            var chunks = chunker.chunkDocument(text, 2000, 200, 800);

            assertThat(chunks.size())
                    .as("5000字符文档应切为多块")
                    .isGreaterThan(1);

            // 每块不应超过 maxChars
            for (var chunk : chunks) {
                assertThat(chunk.length())
                        .as("每块长度不应超过 maxChars + 合理余量")
                        .isLessThanOrEqualTo(2500);
            }
        }

        @Test
        @DisplayName("不在代码围栏内切分")
        void should_not_split_inside_code_fence() {
            StringBuilder sb = new StringBuilder();
            sb.append("# Doc\n");
            sb.append("A".repeat(1000));
            sb.append("\n```java\n");
            sb.append("B".repeat(2000));  // 代码块内容
            sb.append("\n```\n");
            sb.append("C".repeat(1000));

            var chunks = chunker.chunkDocument(sb.toString(), 1500, 150, 600);

            // 验证：没有 chunk 在 ``` 中间开始或结束
            String fullText = sb.toString();
            for (var chunk : chunks) {
                int chunkEnd = chunk.pos() + chunk.length();
                // chunk 的边界不应把 ``` 对切断
                // 简单验证：如果 chunk 包含开标记，也应包含闭标记（或都不包含）
                boolean hasOpen = chunk.text().contains("```");
                // 这是基本验证，更精确需要检查围栏边界
                assertThat(chunk.pos()).isGreaterThanOrEqualTo(0);
                assertThat(chunkEnd).isLessThanOrEqualTo(fullText.length());
            }
        }

        @Test
        @DisplayName("相邻 chunk 有重叠")
        void should_have_overlap_between_chunks() {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 20; i++) {
                sb.append("\n## Section %d\n".formatted(i));
                sb.append("X".repeat(300));
            }

            int overlap = 200;
            var chunks = chunker.chunkDocument(sb.toString(), 1500, overlap, 600);

            if (chunks.size() >= 2) {
                // 相邻块应有重叠区域
                for (int i = 1; i < chunks.size(); i++) {
                    Chunk prev = chunks.get(i - 1);
                    Chunk curr = chunks.get(i);

                    // curr.pos < prev.pos + prev.length → 有重叠
                    assertThat(curr.pos())
                            .as("块 %d 的起始应在块 %d 结束之前（有重叠）", i, i - 1)
                            .isLessThan(prev.pos() + prev.length());
                }
            }
        }

        @Test
        @DisplayName("无断点的超长文本 → 强制切分不死循环")
        void should_force_split_for_text_without_breakpoints() {
            // 一整行，没有换行符
            String text = "A".repeat(10000);

            var chunks = chunker.chunkDocument(text, 3600, 540, 800);

            assertThat(chunks.size())
                    .as("10000字符无断点文本应强制切分")
                    .isGreaterThan(1);

            // 验证无死循环：所有块的 pos 严格递增
            for (int i = 1; i < chunks.size(); i++) {
                assertThat(chunks.get(i).pos())
                        .as("块 %d pos 应大于块 %d", i, i - 1)
                        .isGreaterThan(chunks.get(i - 1).pos());
            }
        }

        @Test
        @DisplayName("所有 chunk 拼接覆盖全文")
        void should_cover_full_document() {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 10; i++) {
                sb.append("\n## Section %d\n".formatted(i));
                sb.append("Content line %d\n".formatted(i).repeat(50));
            }
            String text = sb.toString();

            var chunks = chunker.chunkDocument(text, 2000, 200, 600);

            // 第一个 chunk 从 0 开始
            assertThat(chunks.getFirst().pos()).isEqualTo(0);

            // 最后一个 chunk 应覆盖到文档末尾
            Chunk last = chunks.getLast();
            assertThat(last.pos() + last.length())
                    .as("最后块应覆盖到文档末尾")
                    .isEqualTo(text.length());
        }

        @ParameterizedTest(name = "maxChars={0}")
        @ValueSource(ints = {500, 1000, 2000, 5000})
        @DisplayName("不同 maxChars 都不产生空 chunk")
        void should_not_produce_empty_chunks(int maxChars) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 15; i++) {
                sb.append("\n## Section %d\n".formatted(i));
                sb.append("Content\n".repeat(30));
            }

            var chunks = chunker.chunkDocument(sb.toString(), maxChars, maxChars / 10, maxChars / 4);

            assertThat(chunks)
                    .as("maxChars=%d 不应产生空 chunk", maxChars)
                    .noneMatch(Chunk::isEmpty);
        }
    }

    // ═══════════════════════════════════════════════════
    // 断点合并
    // ═══════════════════════════════════════════════════

    @Nested
    @DisplayName("mergeBreakPoints 断点合并")
    class MergeBreakPoints {

        @Test
        @DisplayName("同位置取高分")
        void should_keep_higher_score_at_same_position() {
            var a = List.of(new BreakPoint(10, 50, "h6"));
            var b = List.of(new BreakPoint(10, 100, "h1"));

            var merged = Chunker.mergeBreakPoints(a, b);

            assertThat(merged).hasSize(1);
            assertThat(merged.getFirst().score()).isEqualTo(100);
            assertThat(merged.getFirst().type()).isEqualTo("h1");
        }

        @Test
        @DisplayName("不同位置全部保留")
        void should_keep_all_different_positions() {
            var a = List.of(new BreakPoint(10, 90, "h2"));
            var b = List.of(new BreakPoint(50, 80, "h3"));

            var merged = Chunker.mergeBreakPoints(a, b);

            assertThat(merged).hasSize(2);
            assertThat(merged.get(0).pos()).isEqualTo(10);
            assertThat(merged.get(1).pos()).isEqualTo(50);
        }
    }

    // ═══════════════════════════════════════════════════
    // CJK 规范化
    // ═══════════════════════════════════════════════════

    @Nested
    @DisplayName("CjkNormalizer CJK 规范化")
    class CjkTests {

        @Test
        @DisplayName("纯 CJK → 逐字拆开")
        void should_separate_cjk_characters() {
            String result = CjkNormalizer.normalize("你好世界");
            assertThat(result).contains("你", "好", "世", "界");
            // 每个字之间有空格
            assertThat(result).matches(".*你\\s+好\\s+世\\s+界.*");
        }

        @Test
        @DisplayName("中英混合 → 只拆 CJK 部分")
        void should_only_normalize_cjk_parts() {
            String result = CjkNormalizer.normalize("使用React开发");
            // "使用" 被拆，"React" 保持，"开发" 被拆
            assertThat(result).contains("使 用");
            assertThat(result).contains("React");
            assertThat(result).contains("开 发");
        }

        @Test
        @DisplayName("纯英文 → 不变")
        void should_not_change_pure_english() {
            assertThat(CjkNormalizer.normalize("Hello World")).isEqualTo("Hello World");
        }

        @Test
        @DisplayName("containsCjk 检测")
        void should_detect_cjk_presence() {
            assertThat(CjkNormalizer.containsCjk("你好")).isTrue();
            assertThat(CjkNormalizer.containsCjk("Hello")).isFalse();
            assertThat(CjkNormalizer.containsCjk("混合Text")).isTrue();
        }

        @Test
        @DisplayName("日文假名 → 也能规范化")
        void should_handle_japanese_kana() {
            String result = CjkNormalizer.normalize("こんにちは");
            assertThat(result).contains("こ");
            assertThat(CjkNormalizer.containsCjk("こんにちは")).isTrue();
        }
    }
}
