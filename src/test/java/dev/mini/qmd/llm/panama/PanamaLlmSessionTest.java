package dev.mini.qmd.llm.panama;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIf;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Panama FFM 集成测试 — 加载真实 GGUF 模型，验证嵌入功能。
 * <p>
 * 需要条件：
 * <ul>
 *   <li>llama.cpp 已编译（libllama.so + libllama_shim.so 存在）</li>
 *   <li>GGUF 嵌入模型已下载（embeddinggemma-300M-Q8_0.gguf）</li>
 * </ul>
 * <p>
 * 如果模型不存在，测试自动跳过（不阻断 CI）。
 * <p>
 * 运行方式：
 * <pre>
 * ./gradlew test --tests "dev.mini.qmd.llm.panama.*" \
 *   -Djava.library.path=/home/magene/runtime/ai/llama.cpp/build/bin \
 *   --enable-native-access=ALL-UNNAMED
 * </pre>
 */
@DisplayName("Panama FFM 集成测试")
@EnabledIf("modelAvailable")
class PanamaLlmSessionTest {

    static final String MODEL_PATH = System.getProperty("user.home")
            + "/.cache/qmd/models/embeddinggemma-300M-Q8_0.gguf";

    /** JUnit 条件检查：模型文件存在才运行 */
    static boolean modelAvailable() {
        return Files.exists(Path.of(MODEL_PATH));
    }

    // ═══════════════════════════════════════════════════
    // 模型加载
    // ═══════════════════════════════════════════════════

    @Nested
    @DisplayName("模型加载")
    class ModelLoading {

        @Test
        @DisplayName("加载 GGUF 模型 → 非 NULL 指针")
        void should_load_gguf_model() {
            LlamaNative.ensureInitialized();
            var model = LlamaNative.loadModel(MODEL_PATH, 0);
            assertThat(model).isNotNull();
            assertThat(model.address()).isNotEqualTo(0);
            LlamaNative.freeModel(model);
        }

        @Test
        @DisplayName("获取嵌入维度 → 768（embeddinggemma-300M）")
        void should_get_embedding_dimension() {
            LlamaNative.ensureInitialized();
            var model = LlamaNative.loadModel(MODEL_PATH, 0);
            int dim = LlamaNative.getEmbeddingDimension(model);
            assertThat(dim).as("embeddinggemma-300M 维度应为 768").isEqualTo(768);
            LlamaNative.freeModel(model);
        }
    }

    // ═══════════════════════════════════════════════════
    // 嵌入功能
    // ═══════════════════════════════════════════════════

    @Nested
    @DisplayName("嵌入功能")
    class Embedding {

        private PanamaLlmSession session;

        @BeforeEach
        void setUp() {
            session = new PanamaLlmSession(MODEL_PATH);
        }

        @AfterEach
        void tearDown() {
            if (session != null) session.close();
        }

        @Test
        @DisplayName("嵌入英文文本 → 768 维向量")
        void should_embed_english_text() {
            var result = session.embed("Hello world", false);
            assertThat(result.embedding()).hasSize(768);
            assertThat(result.model()).isNotEmpty();
        }

        @Test
        @DisplayName("嵌入中文文本 → 768 维向量")
        void should_embed_chinese_text() {
            var result = session.embed("你好世界", false);
            assertThat(result.embedding()).hasSize(768);
        }

        @Test
        @DisplayName("同文本两次嵌入 → 向量相同（确定性）")
        void should_produce_deterministic_embeddings() {
            var r1 = session.embed("React hooks configuration", false);
            var r2 = session.embed("React hooks configuration", false);

            for (int i = 0; i < 768; i++) {
                assertThat(r1.embedding()[i])
                        .as("维度 %d 应相同", i)
                        .isEqualTo(r2.embedding()[i]);
            }
        }

        @Test
        @DisplayName("L2 归一化 → 向量长度为 1")
        void should_produce_unit_vectors() {
            var result = session.embed("test embedding normalization", false);
            float norm = 0;
            for (float v : result.embedding()) norm += v * v;
            assertThat(Math.sqrt(norm))
                    .as("L2 范数应为 1.0（单位向量）")
                    .isCloseTo(1.0, org.assertj.core.data.Offset.offset(0.01d));
        }

        @Test
        @DisplayName("语义相近文本 → cosine similarity 高")
        void should_have_high_similarity_for_related_texts() {
            var v1 = session.embed("React hooks useState tutorial", true).embedding();
            var v2 = session.embed("How to use React useState hook", true).embedding();
            var v3 = session.embed("Python dictionary operations guide", true).embedding();

            double sim12 = cosineSimilarity(v1, v2);
            double sim13 = cosineSimilarity(v1, v3);

            assertThat(sim12)
                    .as("React 相关文本相似度应 > 0.7")
                    .isGreaterThan(0.7);
            assertThat(sim12)
                    .as("相关文本应比不相关文本更相似")
                    .isGreaterThan(sim13);
        }

        @Test
        @DisplayName("查询和文档不对称嵌入 → 仍能匹配")
        void should_handle_asymmetric_embedding() {
            var queryResult = session.embed("React hooks", true);
            var docResult = session.embed("React hooks are functions that let you use state in functional components", false);

            double similarity = cosineSimilarity(queryResult.embedding(), docResult.embedding());
            assertThat(similarity)
                    .as("查询和相关文档应有正相似度")
                    .isGreaterThan(0.3);
        }

        @Test
        @DisplayName("批量嵌入 → 结果数等于输入数")
        void should_embed_batch() {
            var texts = java.util.List.of("first text", "second text", "third text");
            var results = session.embedBatch(texts, false);
            assertThat(results).hasSize(3);
            results.forEach(r -> assertThat(r.embedding()).hasSize(768));
        }
    }

    // ─── 辅助方法 ──────────────────────────────────────

    static double cosineSimilarity(float[] a, float[] b) {
        double dot = 0, normA = 0, normB = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            normA += a[i] * a[i];
            normB += b[i] * b[i];
        }
        return dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }
}
