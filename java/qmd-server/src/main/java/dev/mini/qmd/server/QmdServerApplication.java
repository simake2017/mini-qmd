package dev.mini.qmd.server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * mini-qmd Web 服务器 — Spring Boot WebFlux 入口。
 * <p>
 * 提供：
 * <ul>
 *   <li>REST API：/api/search, /api/embed, /api/rerank, /api/collections</li>
 *   <li>MCP HTTP：/mcp（JSON-RPC 2.0）</li>
 *   <li>健康检查：/actuator/health</li>
 * </ul>
 * <p>
 * 启动：
 * <pre>{@code
 * // 1. 确保 C++ daemon 已启动
 * ./cpp/build/server/qmd-engine-server &
 *
 * // 2. 启动 Spring Boot
 * cd java && ./gradlew :qmd-server:bootRun
 * }</pre>
 *
 * @see dev.mini.qmd.server.config.LlmConfig LLM 配置
 * @see dev.mini.qmd.server.controller.SearchController 搜索 API
 * @see dev.mini.qmd.server.controller.McpController MCP HTTP
 */
@SpringBootApplication
public class QmdServerApplication {

    public static void main(String[] args) {
        SpringApplication.run(QmdServerApplication.class, args);
    }
}
