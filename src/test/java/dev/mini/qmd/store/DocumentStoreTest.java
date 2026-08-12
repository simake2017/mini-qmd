package dev.mini.qmd.store;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * DocumentStore 存储层测试
 * <p>
 * 使用 SQLite 内存模式（:memory:），每个测试独立的 DB 实例。
 */
@DisplayName("DocumentStore 存储层")
class DocumentStoreTest {

    private DocumentStore store;
    private Path tempDir;

    @BeforeEach
    void setUp() throws IOException {
        store = new DocumentStore(":memory:");
        tempDir = Files.createTempDirectory("mini-qmd-test");
    }

    @AfterEach
    void tearDown() throws IOException {
        store.close();
        // 清理临时目录
        try (var walk = Files.walk(tempDir)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        }
    }

    // ═══════════════════════════════════════════════════
    // DB 初始化
    // ═══════════════════════════════════════════════════

    @Nested
    @DisplayName("DB 初始化")
    class Init {

        @Test
        @DisplayName("打开内存数据库 → 表已创建")
        void should_create_all_tables() {
            var status = store.getStatus();

            assertThat(status).containsKeys("activeDocuments", "contentEntries", "collections");
            assertThat(status.get("activeDocuments")).isEqualTo(0);
        }
    }

    // ═══════════════════════════════════════════════════
    // 索引管线
    // ═══════════════════════════════════════════════════

    @Nested
    @DisplayName("reindexCollection 索引")
    class Reindex {

        @Test
        @DisplayName("索引 markdown 文件 → 入库")
        void should_index_markdown_files() throws IOException {
            // 创建测试文件
            writeMd("readme.md", "# 项目说明\n这是一个测试项目。");
            writeMd("guide.md", "# 使用指南\n## 安装\n运行 npm install\n## 配置\n修改 config.yml");

            var result = store.reindexCollection("test", tempDir, "*.md");

            assertThat(result.indexed()).as("新增文档数").isEqualTo(2);
            assertThat(result.updated()).isEqualTo(0);
            assertThat(result.unchanged()).isEqualTo(0);

            var status = store.getStatus();
            assertThat(status.get("activeDocuments")).isEqualTo(2);
        }

        @Test
        @DisplayName("重复索引相同内容 → unchanged")
        void should_detect_unchanged_files() throws IOException {
            writeMd("readme.md", "# 项目说明\n内容不变");

            store.reindexCollection("test", tempDir, "*.md");
            var result = store.reindexCollection("test", tempDir, "*.md");

            assertThat(result.indexed()).isEqualTo(0);
            assertThat(result.unchanged()).isEqualTo(1);
        }

        @Test
        @DisplayName("修改文件内容 → updated")
        void should_detect_updated_files() throws IOException {
            writeMd("readme.md", "# 项目说明\n原始内容");
            store.reindexCollection("test", tempDir, "*.md");

            writeMd("readme.md", "# 项目说明\n修改后的内容");
            var result = store.reindexCollection("test", tempDir, "*.md");

            assertThat(result.updated()).isEqualTo(1);
            assertThat(result.unchanged()).isEqualTo(0);
        }

        @Test
        @DisplayName("删除文件 → removed（标记 inactive）")
        void should_deactivate_removed_files() throws IOException {
            writeMd("keep.md", "# 保留\n内容");
            writeMd("remove.md", "# 删除\n内容");
            store.reindexCollection("test", tempDir, "*.md");

            Files.delete(tempDir.resolve("remove.md"));
            var result = store.reindexCollection("test", tempDir, "*.md");

            assertThat(result.removed()).isEqualTo(1);
            assertThat(result.unchanged()).isEqualTo(1);

            var status = store.getStatus();
            assertThat(status.get("activeDocuments")).isEqualTo(1);
        }

        @Test
        @DisplayName("隐藏文件不索引")
        void should_skip_hidden_files() throws IOException {
            writeMd(".hidden.md", "# 隐藏\n不应索引");
            writeMd("visible.md", "# 可见\n应该索引");

            var result = store.reindexCollection("test", tempDir, "*.md");

            assertThat(result.indexed()).isEqualTo(1);
        }

        @Test
        @DisplayName("空文件不索引")
        void should_skip_empty_files() throws IOException {
            writeMd("empty.md", "   \n  \n  ");
            writeMd("has-content.md", "# 有内容");

            var result = store.reindexCollection("test", tempDir, "*.md");

            assertThat(result.indexed()).isEqualTo(1);
        }
    }

    // ═══════════════════════════════════════════════════
    // BM25 搜索
    // ═══════════════════════════════════════════════════

    @Nested
    @DisplayName("searchFTS BM25 搜索")
    class SearchFTS {

        @BeforeEach
        void indexTestData() throws IOException {
            writeMd("react-hooks.md", "# React Hooks 配置\n## 使用 useState\nReact hooks 的配置方法");
            writeMd("java-stream.md", "# Java Stream API\n## 流式处理\nJava 8 引入的 Stream API");
            writeMd("python-dict.md", "# Python 字典\n## dict 操作\nPython 字典的使用方法");

            store.reindexCollection("notes", tempDir, "*.md");
        }

        @Test
        @DisplayName("关键词搜索 → 匹配文档")
        void should_find_matching_documents() {
            var results = store.searchFTS("React hooks");

            assertThat(results).isNotEmpty();
            assertThat(results.getFirst().document().path())
                    .as("React 文档应排第一")
                    .contains("react");
        }

        @Test
        @DisplayName("分数归一化 → [0, 1) 范围")
        void should_normalize_scores() {
            var results = store.searchFTS("React");

            for (var r : results) {
                assertThat(r.score())
                        .as("分数应在 [0, 1) 范围")
                        .isGreaterThanOrEqualTo(0.0)
                        .isLessThan(1.0);
            }
        }

        @Test
        @DisplayName("集合过滤 → 只返回指定集合")
        void should_filter_by_collection() throws IOException {
            // 添加另一个集合
            Path otherDir = Files.createTempDirectory("mini-qmd-other");
            writeMd(otherDir, "other.md", "# 其他集合\nReact 的另一面");
            store.reindexCollection("other", otherDir, "*.md");

            var results = store.searchFTS("React", 20, "notes");

            assertThat(results).allSatisfy(r ->
                    assertThat(r.document().collection()).isEqualTo("notes")
            );

            // 清理
            try (var walk = Files.walk(otherDir)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                    try { Files.deleteIfExists(p); } catch (IOException ignored) {}
                });
            }
        }

        @Test
        @DisplayName("空查询 → 空结果")
        void should_return_empty_for_empty_query() {
            assertThat(store.searchFTS("")).isEmpty();
            assertThat(store.searchFTS("   ")).isEmpty();
        }

        @Test
        @DisplayName("无匹配 → 空结果")
        void should_return_empty_for_no_match() {
            var results = store.searchFTS("xyznonexistent12345");
            assertThat(results).isEmpty();
        }
    }

    // ═══════════════════════════════════════════════════
    // FTS5 查询构建
    // ═══════════════════════════════════════════════════

    @Nested
    @DisplayName("FtsQueryBuilder 查询构建")
    class QueryBuilder {

        @ParameterizedTest(name = "'{0}' → '{1}'")
        @CsvSource({
                "'react hooks',     '\"react\"* AND \"hooks\"*'",
                "'\"react hooks\"',  '\"react hooks\"'",
                "'multi-agent',     '\"multi agent\"'",
        })
        @DisplayName("各种查询语法正确转换")
        void should_build_fts5_query(String input, String expected) {
            assertThat(FtsQueryBuilder.build(input)).isEqualTo(expected);
        }

        @Test
        @DisplayName("否定查询 → NOT 子句")
        void should_handle_negation() {
            String result = FtsQueryBuilder.build("react hooks -deprecated");
            assertThat(result).contains("AND");
            assertThat(result).contains("NOT");
        }

        @Test
        @DisplayName("纯否定 → null（FTS5 不支持）")
        void should_return_null_for_only_negative() {
            assertThat(FtsQueryBuilder.build("-deprecated")).isNull();
        }

        @Test
        @DisplayName("空查询 → null")
        void should_return_null_for_empty() {
            assertThat(FtsQueryBuilder.build("")).isNull();
            assertThat(FtsQueryBuilder.build(null)).isNull();
        }
    }

    // ═══════════════════════════════════════════════════
    // SHA-256 + 标题提取
    // ═══════════════════════════════════════════════════

    @Nested
    @DisplayName("工具方法")
    class Utils {

        @Test
        @DisplayName("SHA-256 确定性")
        void should_produce_deterministic_hash() {
            String h1 = DocumentStore.sha256("hello world");
            String h2 = DocumentStore.sha256("hello world");
            assertThat(h1).isEqualTo(h2);
            assertThat(h1).hasSize(64); // SHA-256 = 64 hex chars
        }

        @Test
        @DisplayName("不同内容 → 不同 hash")
        void should_produce_different_hash_for_different_content() {
            assertThat(DocumentStore.sha256("hello"))
                    .isNotEqualTo(DocumentStore.sha256("world"));
        }

        @Test
        @DisplayName("标题提取：H1 优先")
        void should_extract_h1_title() {
            assertThat(DocumentStore.extractTitle("# My Title\nBody", "file.md"))
                    .isEqualTo("My Title");
        }

        @Test
        @DisplayName("标题提取：无 H1 → 文件名")
        void should_fallback_to_filename() {
            assertThat(DocumentStore.extractTitle("No heading here", "my-doc.md"))
                    .isEqualTo("my-doc");
        }
    }

    // ─── 辅助方法 ──────────────────────────────────────

    private void writeMd(String name, String content) throws IOException {
        Files.writeString(tempDir.resolve(name), content, StandardCharsets.UTF_8);
    }

    private void writeMd(Path dir, String name, String content) throws IOException {
        Files.writeString(dir.resolve(name), content, StandardCharsets.UTF_8);
    }
}
