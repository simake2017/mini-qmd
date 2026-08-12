package dev.mini.qmd.server;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.test.StepVerifier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Spring Boot 集成测试 — 验证 WebFlux 服务器启动和 API 响应。
 * <p>
 * 测试策略：
 * - 使用随机端口启动完整 Spring 上下文
 * - 用 WebClient 调用 REST API
 * - LLM 功能取决于 daemon 是否可用（允许跳过）
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class QmdServerApplicationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private WebClient.Builder webClientBuilder;

    @Test
    void contextLoads() {
        // Spring 上下文成功加载
    }

    @Test
    void should_respond_to_health_check() {
        var client = webClientBuilder.baseUrl("http://localhost:" + port).build();

        StepVerifier.create(
                client.get().uri("/health")
                        .retrieve()
                        .bodyToMono(String.class)
        )
        .assertNext(body -> {
            assertThat(body).contains("ok");
        })
        .verifyComplete();
    }

    @Test
    void should_respond_to_status() {
        var client = webClientBuilder.baseUrl("http://localhost:" + port).build();

        StepVerifier.create(
                client.get().uri("/api/status")
                        .retrieve()
                        .bodyToMono(String.class)
        )
        .assertNext(body -> {
            assertThat(body).contains("mini-qmd");
            assertThat(body).contains("llm_available");
        })
        .verifyComplete();
    }

    @Test
    void should_respond_to_mcp_ping() {
        var client = webClientBuilder.baseUrl("http://localhost:" + port).build();

        String request = """
                {"jsonrpc":"2.0","id":1,"method":"ping"}
                """;

        StepVerifier.create(
                client.post().uri("/mcp")
                        .header("Content-Type", "application/json")
                        .bodyValue(request)
                        .retrieve()
                        .bodyToMono(String.class)
        )
        .assertNext(body -> {
            assertThat(body).contains("ok");
            assertThat(body).contains("\"id\":1");
        })
        .verifyComplete();
    }

    @Test
    void should_list_mcp_tools() {
        var client = webClientBuilder.baseUrl("http://localhost:" + port).build();

        String request = """
                {"jsonrpc":"2.0","id":2,"method":"tools/list"}
                """;

        StepVerifier.create(
                client.post().uri("/mcp")
                        .header("Content-Type", "application/json")
                        .bodyValue(request)
                        .retrieve()
                        .bodyToMono(String.class)
        )
        .assertNext(body -> {
            assertThat(body).contains("tools");
            assertThat(body).contains("embed");
            assertThat(body).contains("rerank");
            assertThat(body).contains("generate");
        })
        .verifyComplete();
    }
}
