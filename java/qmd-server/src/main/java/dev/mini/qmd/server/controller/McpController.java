package dev.mini.qmd.server.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.mini.qmd.llm.DaemonIpcLlmSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

import java.util.Map;

/**
 * MCP HTTP 控制器 — 实现 MCP（Model Context Protocol）JSON-RPC 2.0 over HTTP。
 * <p>
 * 端点：
 * <ul>
 *   <li>POST /mcp — JSON-RPC 2.0 请求</li>
 *   <li>GET /health — 健康检查</li>
 * </ul>
 * <p>
 * 支持的 JSON-RPC method：
 * <ul>
 *   <li>tools/list — 列出可用工具</li>
 *   <li>tools/call — 调用工具（embed, rerank, generate, search）</li>
 *   <li>resources/list — 列出资源（预留）</li>
 *   <li>ping — 心跳</li>
 * </ul>
 * <p>
 * 示例请求：
 * <pre>{@code
 * POST /mcp
 * {
 *   "jsonrpc": "2.0",
 *   "id": 1,
 *   "method": "tools/call",
 *   "params": {
 *     "name": "embed",
 *     "arguments": {"text": "Hello", "is_query": false}
 *   }
 * }
 * }</pre>
 */
@RestController
public class McpController {

    private static final Logger log = LoggerFactory.getLogger(McpController.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired(required = false)
    private DaemonIpcLlmSession llmSession;

    @Autowired(required = false)
    private dev.mini.qmd.search.HybridSearch hybridSearch;

    /**
     * MCP JSON-RPC 2.0 端点。
     */
    @PostMapping("/mcp")
    public Mono<JsonNode> handleMcp(@RequestBody JsonNode request) {
        return Mono.fromCallable(() -> {
            // JSON-RPC 2.0 验证
            if (!request.has("jsonrpc") || !"2.0".equals(request.get("jsonrpc").asText())) {
                return makeError(null, -32600, "Invalid Request: missing jsonrpc 2.0");
            }

            String method = request.has("method") ? request.get("method").asText() : "";
            JsonNode id = request.has("id") ? request.get("id") : null;
            JsonNode params = request.has("params") ? request.get("params") : JSON.createObjectNode();

            log.debug("MCP request: method={}, id={}", method, id);

            return switch (method) {
                case "initialize" -> handleInitialize(id);
                case "tools/list" -> handleToolsList(id);
                case "tools/call" -> handleToolsCall(id, params);
                case "ping" -> makeResponse(id, JSON.createObjectNode().put("status", "ok"));
                default -> makeError(id, -32601, "Method not found: " + method);
            };
        });
    }

    /**
     * 健康检查端点。
     */
    @GetMapping("/health")
    public Mono<Map<String, Object>> health() {
        return Mono.fromCallable(() -> Map.<String, Object>of(
                "status", "ok",
                "llm_available", llmSession != null,
                "server", "mini-qmd"
        ));
    }

    // ─── MCP method handlers ──────────────────────────

    private JsonNode handleInitialize(JsonNode id) {
        var result = JSON.createObjectNode();
        result.put("protocolVersion", "2024-11-05");
        result.put("serverInfo", "mini-qmd 0.2.0");

        var capabilities = result.putObject("capabilities");
        capabilities.putObject("tools");
        capabilities.putObject("resources");

        return makeResponse(id, result);
    }

    private JsonNode handleToolsList(JsonNode id) {
        var tools = JSON.createArrayNode();

        // embed tool
        tools.add(buildTool("embed", "Embed text into a vector",
                """
                {"type":"object","properties":{"text":{"type":"string"},"is_query":{"type":"boolean","default":false}},"required":["text"]}
                """));

        // rerank tool
        tools.add(buildTool("rerank", "Rerank a query-document pair",
                """
                {"type":"object","properties":{"query":{"type":"string"},"document":{"type":"string"}},"required":["query","document"]}
                """));

        // generate tool
        tools.add(buildTool("generate", "Generate text from a prompt",
                """
                {"type":"object","properties":{"prompt":{"type":"string"},"grammar":{"type":"string"},"max_tokens":{"type":"integer","default":100}},"required":["prompt"]}
                """));

        // search tool
        tools.add(buildTool("search", "Hybrid search (BM25 + vector + rerank)",
                """
                {"type":"object","properties":{"query":{"type":"string"},"limit":{"type":"integer","default":10},"collection":{"type":"string"}},"required":["query"]}
                """));

        var result = JSON.createObjectNode();
        result.set("tools", tools);
        return makeResponse(id, result);
    }

    private JsonNode handleToolsCall(JsonNode id, JsonNode params) {
        String name = params.has("name") ? params.get("name").asText() : "";
        JsonNode args = params.has("arguments") ? params.get("arguments") : JSON.createObjectNode();

        if (llmSession == null) {
            return makeError(id, -32000, "LLM session not available");
        }

        try {
            return switch (name) {
                case "embed" -> callEmbed(id, args);
                case "rerank" -> callRerank(id, args);
                case "generate" -> callGenerate(id, args);
                case "search" -> callSearch(id, args);
                default -> makeError(id, -32602, "Unknown tool: " + name);
            };
        } catch (Exception e) {
            log.error("Tool call failed: {} - {}", name, e.getMessage());
            return makeError(id, -32000, "Tool call failed: " + e.getMessage());
        }
    }

    private JsonNode callEmbed(JsonNode id, JsonNode args) throws Exception {
        String text = args.has("text") ? args.get("text").asText() : "";
        boolean isQuery = args.has("is_query") && args.get("is_query").asBoolean();

        if (text.isBlank()) {
            return makeError(id, -32602, "text is required");
        }

        float[] vec = llmSession.embed(text, isQuery);

        var vecArray = JSON.createArrayNode();
        for (float v : vec) vecArray.add(v);

        var result = JSON.createObjectNode();
        result.put("text", text);
        result.set("embedding", vecArray);
        result.put("dimension", vec.length);

        return makeResponse(id, result);
    }

    private JsonNode callRerank(JsonNode id, JsonNode args) throws Exception {
        String query = args.has("query") ? args.get("query").asText() : "";
        String document = args.has("document") ? args.get("document").asText() : "";

        if (query.isBlank() || document.isBlank()) {
            return makeError(id, -32602, "query and document are required");
        }

        float score = llmSession.rerank(query, document);

        var result = JSON.createObjectNode();
        result.put("score", score);
        return makeResponse(id, result);
    }

    private JsonNode callGenerate(JsonNode id, JsonNode args) throws Exception {
        String prompt = args.has("prompt") ? args.get("prompt").asText() : "";
        String grammar = args.has("grammar") ? args.get("grammar").asText() : null;
        int maxTokens = args.has("max_tokens") ? args.get("max_tokens").asInt() : 100;

        if (prompt.isBlank()) {
            return makeError(id, -32602, "prompt is required");
        }

        String generated = llmSession.generate(prompt, grammar, maxTokens);

        var result = JSON.createObjectNode();
        result.put("generated", generated);
        return makeResponse(id, result);
    }

    private JsonNode callSearch(JsonNode id, JsonNode args) throws Exception {
        if (hybridSearch == null) {
            return makeError(id, -32000, "Search engine not available");
        }

        String query = args.has("query") ? args.get("query").asText() : "";
        int limit = args.has("limit") ? args.get("limit").asInt() : 10;
        String collection = args.has("collection") ? args.get("collection").asText() : null;

        if (query.isBlank()) {
            return makeError(id, -32602, "query is required");
        }

        var results = hybridSearch.search(query, limit, collection);

        var resultsArray = JSON.createArrayNode();
        for (var h : results) {
            var item = JSON.createObjectNode();
            item.put("rank", h.rank());
            item.put("file", h.document().displayPath());
            item.put("title", h.document().title());
            item.put("score", h.score());
            item.put("rrfScore", h.rrfScore());
            item.put("rerankScore", h.rerankScore());
            resultsArray.add(item);
        }

        var result = JSON.createObjectNode();
        result.put("query", query);
        result.put("count", results.size());
        result.set("results", resultsArray);
        return makeResponse(id, result);
    }

    // ─── JSON-RPC helpers ─────────────────────────────

    private JsonNode buildTool(String name, String description, String inputSchemaJson) {
        try {
            var tool = JSON.createObjectNode();
            tool.put("name", name);
            tool.put("description", description);
            tool.set("inputSchema", JSON.readTree(inputSchemaJson));
            return tool;
        } catch (Exception e) {
            throw new RuntimeException("Failed to build tool schema", e);
        }
    }

    private ObjectNode makeResponse(JsonNode id, JsonNode result) {
        var resp = JSON.createObjectNode();
        resp.put("jsonrpc", "2.0");
        if (id != null) resp.set("id", id);
        resp.set("result", result);
        return resp;
    }

    private ObjectNode makeError(JsonNode id, int code, String message) {
        var resp = JSON.createObjectNode();
        resp.put("jsonrpc", "2.0");
        if (id != null) resp.set("id", id);
        var error = resp.putObject("error");
        error.put("code", code);
        error.put("message", message);
        return resp;
    }
}
