package dev.mini.qmd.llm;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIf;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * DaemonIpcLlmSession 集成测试 — 验证 Java → C++ daemon → llama.cpp 链路。
 * <p>
 * 测试条件：
 * - C++ qmd-engine-server 已编译：cpp/build/server/qmd-engine-server
 * - GGUF 模型已下载
 */
@EnabledIf("daemonAvailable")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class DaemonIpcLlmSessionTest {

    static final Path SERVER_PATH = findServerPath();
    static final Path EMBED_MODEL = Path.of(System.getProperty("user.home"),
            ".cache/qmd/models/embeddinggemma-300M-Q8_0.gguf");
    static final Path RERANKER_MODEL = Path.of(System.getProperty("user.home"),
            ".cache/qmd/models/qwen3-reranker-0.6b-q8_0.gguf");

    private static Path findServerPath() {
        var candidates = java.util.List.of(
            Path.of("../cpp/build/server/qmd-engine-server"),
            Path.of("../../cpp/build/server/qmd-engine-server"),
            Path.of("/home/magene/runtime/ai/mini-qmd/cpp/build/server/qmd-engine-server")
        );
        for (Path p : candidates) {
            Path abs = p.toAbsolutePath().normalize();
            if (Files.exists(abs)) return abs;
        }
        return candidates.getLast().toAbsolutePath().normalize();
    }

    static boolean daemonAvailable() {
        return Files.exists(SERVER_PATH) && Files.exists(EMBED_MODEL);
    }

    static DaemonIpcLlmSession session;

    @BeforeAll
    static void setUp() throws Exception {
        session = DaemonIpcLlmSession.startAndConnect(SERVER_PATH);
    }

    @AfterAll
    static void tearDown() throws Exception {
        if (session != null) session.close();
    }

    @Test
    @Order(1)
    void should_get_status() throws Exception {
        var status = session.status();
        assertThat(status.get("version").asText()).isEqualTo("0.1.0");
        assertThat(status.get("embed_model_loaded").asBoolean()).isFalse();
    }

    @Test
    @Order(2)
    void should_load_embed_model() throws Exception {
        session.loadModel("embed", EMBED_MODEL);

        var status = session.status();
        assertThat(status.get("embed_model_loaded").asBoolean()).isTrue();
    }

    @Test
    @Order(3)
    void should_embed_text() throws Exception {
        float[] vec = session.embed("Hello world", false);

        assertThat(vec).hasSize(768);

        // L2 归一化验证
        double norm = 0;
        for (float v : vec) norm += v * v;
        assertThat(Math.sqrt(norm)).isCloseTo(1.0, org.assertj.core.data.Offset.offset(0.001));
    }

    @Test
    @Order(4)
    void should_produce_deterministic_results() throws Exception {
        float[] v1 = session.embed("test determinism", false);
        float[] v2 = session.embed("test determinism", false);

        assertThat(v1).isEqualTo(v2);
    }

    @Test
    @Order(5)
    void should_embed_fast_after_warmup() throws Exception {
        // Warmup
        session.embed("warmup", false);

        // Measure 5 calls
        long totalMs = 0;
        for (int i = 0; i < 5; i++) {
            long start = System.nanoTime();
            session.embed("benchmark text " + i, false);
            totalMs += (System.nanoTime() - start) / 1_000_000;
        }

        long avgMs = totalMs / 5;
        System.out.printf("Daemon embed avg: %dms%n", avgMs);

        // Daemon 模式应该比子进程模式（~600ms）快得多
        // CPU 上大约 50-200ms，GPU 上 ~10ms
        assertThat(avgMs).as("daemon embed should be fast").isLessThan(1000);
    }

    @Test
    @Order(6)
    void should_load_reranker_and_rerank() throws Exception {
        if (!Files.exists(RERANKER_MODEL)) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false, "Reranker model not available");
        }

        session.loadModel("reranker", RERANKER_MODEL);

        float score = session.rerank("React hooks", "useState useEffect tutorial");
        assertThat(score).isBetween(0.0f, 1.0f);
    }
}
