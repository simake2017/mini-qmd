package dev.mini.qmd.search;

import dev.mini.qmd.llm.*;
import dev.mini.qmd.store.DocumentStore;
import dev.mini.qmd.store.SearchResult;
import dev.mini.qmd.store.VectorStore;
import org.junit.jupiter.api.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Comparator;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * HybridSearch 混合搜索测试
 * <p>
 * 使用 MockLlmSession 避免依赖真实模型。
 */
@DisplayName("HybridSearch 混合搜索")
class HybridSearchTest {

    private DocumentStore docStore;
    private VectorStore vecStore;
    private LlmSessionManager llmManager;
    private HybridSearch hybridSearch;
    private Path tempDir;

    @BeforeEach
    void setUp() throws IOException {
        docStore = new DocumentStore(":memory:");
        vecStore = new VectorStore(docStore.getConnection());
        llmManager = new LlmSessionManager(MockLlmSession::new);
        hybridSearch = new HybridSearch(docStore, vecStore, llmManager);
        tempDir = Files.createTempDirectory("mini-qmd-search");
    }

    @AfterEach
    void tearDown() throws IOException {
        llmManager.dispose();
        docStore.close();
        try (var walk = Files.walk(tempDir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        }
    }

    @Nested
    @DisplayName("RRF 融合")
    class RRF {

        @Test
        @DisplayName("单路搜索 → 分数 = weight/(k+rank)")
        void should_compute_rrf_for_single_list() {
            // 准备 mock 搜索结果
            var list = List.of(
                    mockResult("file1", 0.9),
                    mockResult("file2", 0.7),
                    mockResult("file3", 0.5)
            );

            var rrfEntries = hybridSearch.reciprocalRankFusion(List.of(list), 10);

            assertThat(rrfEntries).hasSize(3);
            // rank 1: 2.0/(60+1) + 0.05 bonus = 0.0328 + 0.05 = 0.0828
            assertThat(rrfEntries.getFirst().rrfScore()).isGreaterThan(0.08);
            // rank 递减
            for (int i = 1; i < rrfEntries.size(); i++) {
                assertThat(rrfEntries.get(i).rrfScore())
                        .as("rank %d 分应低于 rank %d", i + 1, i)
                        .isLessThan(rrfEntries.get(i - 1).rrfScore());
            }
        }

        @Test
        @DisplayName("多路融合 → 出现在多路中的文档分更高")
        void should_boost_docs_in_multiple_lists() {
            var list1 = List.of(mockResult("shared", 0.9), mockResult("only1", 0.5));
            var list2 = List.of(mockResult("shared", 0.8), mockResult("only2", 0.6));

            var rrfEntries = hybridSearch.reciprocalRankFusion(List.of(list1, list2), 10);

            // "shared" 出现在两路 → 应排第一
            assertThat(rrfEntries.getFirst().filepath()).contains("shared");
        }

        @Test
        @DisplayName("空输入 → 空输出")
        void should_handle_empty_input() {
            var result = hybridSearch.reciprocalRankFusion(List.of(), 10);
            assertThat(result).isEmpty();
        }
    }

    @Nested
    @DisplayName("完整搜索管线")
    class FullPipeline {

        @BeforeEach
        void indexAndEmbed() throws IOException {
            // 创建测试文档
            Files.writeString(tempDir.resolve("react-hooks.md"),
                    "# React Hooks 配置\n## useState\nReact hooks 的配置方法和最佳实践",
                    StandardCharsets.UTF_8);
            Files.writeString(tempDir.resolve("java-stream.md"),
                    "# Java Stream API\n## 流式处理\nJava 8 引入的 Stream API 用于函数式数据处理",
                    StandardCharsets.UTF_8);
            Files.writeString(tempDir.resolve("python-dict.md"),
                    "# Python 字典\n## dict 操作\nPython 字典是最常用的数据结构之一",
                    StandardCharsets.UTF_8);

            docStore.reindexCollection("notes", tempDir, "*.md");

            // 生成嵌入
            llmManager.withSession(session -> {
                vecStore.generateEmbeddings("notes", session, "mock-v1");
                return null;
            });
        }

        @Test
        @DisplayName("BM25 搜索 → 找到相关文档（不依赖 sqlite-vec）")
        void should_find_docs_via_bm25() {
            var results = docStore.searchFTS("React hooks");
            assertThat(results)
                    .as("BM25 搜索应找到 React 文档（无需向量）")
                    .isNotEmpty();
        }

        @Test
        @DisplayName("混合搜索 → 返回结果（BM25 降级模式也有效）")
        void should_return_hybrid_results() {
            var results = hybridSearch.search("React hooks 配置", 5, null);
            assertThat(results)
                    .as("即使无 sqlite-vec，BM25 也应返回结果")
                    .isNotEmpty();
        }

        @Test
        @DisplayName("混合搜索结果有分数")
        void should_have_scores() {
            var results = hybridSearch.search("React", 5, null);
            assertThat(results).allSatisfy(r ->
                    assertThat(r.score()).isGreaterThanOrEqualTo(0.0));
        }

        @Test
        @DisplayName("HybridResult 包含 RRF 和 rerank 分项")
        void should_include_score_breakdown() {
            var results = hybridSearch.search("React", 5, null);
            if (!results.isEmpty()) {
                var first = results.getFirst();
                assertThat(first.rrfScore()).isGreaterThanOrEqualTo(0.0);
                assertThat(first.rank()).isGreaterThanOrEqualTo(1);
            }
        }
    }

    @Nested
    @DisplayName("LLM 会话管理")
    class SessionManagement {

        @Test
        @DisplayName("withSession → 正确管理引用计数")
        void should_manage_reference_counting() {
            assertThat(llmManager.activeSessionCount()).isEqualTo(0);

            llmManager.withSession(session -> {
                assertThat(llmManager.activeSessionCount()).isEqualTo(1);
                var result = session.embed("test", false);
                assertThat(result.embedding()).isNotNull();
                return null;
            });

            assertThat(llmManager.activeSessionCount()).isEqualTo(0);
        }

        @Test
        @DisplayName("canUnload → 无活跃会话时可卸载")
        void should_allow_unload_when_idle() {
            assertThat(llmManager.canUnload()).isTrue();

            llmManager.withSession(session -> {
                assertThat(llmManager.canUnload()).isFalse();
                return null;
            });

            assertThat(llmManager.canUnload()).isTrue();
        }

        @Test
        @DisplayName("dispose → 销毁会话")
        void should_dispose_session() {
            llmManager.withSession(s -> s.embed("test", false));
            llmManager.dispose();
            assertThat(llmManager.activeSessionCount()).isEqualTo(0);
        }
    }

    // ─── 辅助方法 ──────────────────────────────────────

    private SearchResult mockResult(String filename, double score) {
        var doc = new dev.mini.qmd.store.Document(
                1, "test", filename, filename, "hash_" + filename,
                "body of " + filename, true, "2026-01-01"
        );
        return new SearchResult(doc, score, "fts");
    }
}
