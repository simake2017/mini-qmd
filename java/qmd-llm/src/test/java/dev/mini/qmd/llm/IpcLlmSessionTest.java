package dev.mini.qmd.llm;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * IPC LLM 会话集成测试 — 验证 Java → C++ → llama.cpp 链路。
 * <p>
 * 测试条件：
 * - C++ qmd-cli 已编译：cpp/build/cli/qmd-cli
 * - GGUF 模型已下载：~/.cache/qmd/models/embeddinggemma-300M-Q8_0.gguf
 */
@EnabledIf("cppCliAvailable")
class IpcLlmSessionTest {

    // 从 java/ 子模块目录向上找到 cpp/build/cli/qmd-cli
    static final Path CLI_PATH = findCliPath();
    static final Path MODEL_PATH = Path.of(System.getProperty("user.home"),
            ".cache/qmd/models/embeddinggemma-300M-Q8_0.gguf");

    private static Path findCliPath() {
        // 尝试多个可能的路径
        var candidates = java.util.List.of(
            Path.of("../cpp/build/cli/qmd-cli"),          // 从 qmd-llm/ 目录
            Path.of("../../cpp/build/cli/qmd-cli"),       // 从 java/qmd-llm/ 目录
            Path.of("../../../cpp/build/cli/qmd-cli")     // 从深层目录
        );
        for (Path p : candidates) {
            Path abs = p.toAbsolutePath().normalize();
            if (java.nio.file.Files.exists(abs)) return abs;
        }
        // 兜底：绝对路径
        return Path.of("/home/magene/runtime/ai/mini-qmd/cpp/build/cli/qmd-cli");
    }

    static boolean cppCliAvailable() {
        return Files.exists(CLI_PATH) && Files.exists(MODEL_PATH);
    }

    static IpcLlmSession session;

    @BeforeAll
    static void setUp() {
        session = new IpcLlmSession(CLI_PATH, MODEL_PATH, 768);
    }

    @Test
    void should_embed_english_text() throws Exception {
        float[] vec = session.embed("Hello world", false);

        assertThat(vec).hasSize(768);

        // 验证 L2 归一化
        double norm = 0;
        for (float v : vec) norm += v * v;
        assertThat(Math.sqrt(norm)).isCloseTo(1.0, org.assertj.core.data.Offset.offset(0.001));
    }

    @Test
    void should_produce_deterministic_results() throws Exception {
        float[] v1 = session.embed("test determinism", false);
        float[] v2 = session.embed("test determinism", false);

        assertThat(v1).isEqualTo(v2);
    }

    @Test
    void should_handle_chinese_text() throws Exception {
        float[] vec = session.embed("你好世界", false);

        assertThat(vec).hasSize(768);

        // 验证 L2 归一化
        double norm = 0;
        for (float v : vec) norm += v * v;
        assertThat(Math.sqrt(norm)).isCloseTo(1.0, org.assertj.core.data.Offset.offset(0.001));
    }

    @Test
    void should_rerank_query_document() throws Exception {
        var rerankerModelPath = MODEL_PATH.getParent().resolve("qwen3-reranker-0.6b-q8_0.gguf");
        if (!java.nio.file.Files.exists(rerankerModelPath)) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false, "Qwen3-Reranker model not available");
        }

        var rerankerSession = new IpcLlmSession(CLI_PATH, rerankerModelPath, 0);
        float score = rerankerSession.rerank("React hooks", "useState useEffect tutorial");

        assertThat(score).isBetween(0.0f, 1.0f);
    }

    @Test
    void should_generate_text() throws Exception {
        var generatorModelPath = MODEL_PATH.getParent().resolve("qmd-query-expansion-1.7B-q4_k_m.gguf");
        if (!java.nio.file.Files.exists(generatorModelPath)) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false, "Query expansion model not available");
        }

        var generatorSession = new IpcLlmSession(CLI_PATH, generatorModelPath, 0);
        String output = generatorSession.generate("Tell me about Java", null, 20);

        assertThat(output).isNotBlank();
        assertThat(output.length()).isGreaterThan(10);
    }
}
