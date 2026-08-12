package dev.mini.qmd.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.mini.qmd.sdk.QmdStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.nio.charset.StandardCharsets;

/**
 * MCP（Model Context Protocol）服务器 — AI Agent 的工具接口。
 * <p>
 * 实现 JSON-RPC 2.0 over stdio 传输，暴露四个工具：
 * <ul>
 *   <li>{@code query} — 混合搜索</li>
 *   <li>{@code get} — 单文档检索</li>
 *   <li>{@code multi_get} — 批量检索</li>
 *   <li>{@code status} — 索引状态</li>
 * </ul>
 * <p>
 * MCP 协议核心：
 * <ol>
 *   <li>Client → Server: {@code {"jsonrpc":"2.0","method":"initialize","id":1,...}}</li>
 *   <li>Server → Client: capabilities + server info</li>
 *   <li>Client → Server: {@code {"method":"tools/list"}}</li>
 *   <li>Server → Client: 工具列表 + schema</li>
 *   <li>Client → Server: {@code {"method":"tools/call","params":{"name":"query",...}}}</li>
 *   <li>Server → Client: 搜索结果</li>
 * </ol>
 *
 * @see QmdStore 底层 SDK
 * @see <a href="qmd:src/mcp/server.ts">QMD MCP server</a>
 */
public final class McpServer {

    private static final Logger log = LoggerFactory.getLogger(McpServer.class);
    private static final ObjectMapper json = new ObjectMapper();

    private final QmdStore store;
    private final BufferedReader reader;
    private final PrintWriter writer;

    public McpServer(QmdStore store, InputStream in, OutputStream out) {
        this.store = store;
        this.reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        this.writer = new PrintWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8), true);
    }

    /**
     * 启动 stdio 模式的 MCP 服务器 — 循环读取 JSON-RPC 请求并响应。
     */
    public void serve() {
        log.info("MCP 服务器启动 (stdio)");
        try {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) continue;
                try {
                    var request = json.readTree(line);
                    var response = handleRequest(request);
                    if (response != null) {
                        writer.println(json.writeValueAsString(response));
                        writer.flush();
                    }
                } catch (Exception e) {
                    log.error("处理请求失败: {}", e.getMessage());
                    sendError(null, -32603, "Internal error: " + e.getMessage());
                }
            }
        } catch (IOException e) {
            log.error("MCP 服务器 IO 错误: {}", e.getMessage());
        }
        log.info("MCP 服务器停止");
    }

    // ─── 请求路由 ──────────────────────────────────────

    private JsonNode handleRequest(JsonNode request) {
        String method = request.path("method").asText("");
        var id = request.get("id");
        var params = request.path("params");

        log.debug("MCP 请求: method={}, id={}", method, id);

        return switch (method) {
            case "initialize" -> handleInitialize(id);
            case "notifications/initialized" -> null; // 无需响应
            case "tools/list" -> handleToolsList(id);
            case "tools/call" -> handleToolsCall(id, params);
            default -> {
                log.warn("未知方法: {}", method);
                yield errorResponse(id, -32601, "Method not found: " + method);
            }
        };
    }

    // ─── initialize ────────────────────────────────────

    private JsonNode handleInitialize(JsonNode id) {
        var result = json.createObjectNode();
        result.put("protocolVersion", "2024-11-05");

        var capabilities = result.putObject("capabilities");
        capabilities.putObject("tools");

        var serverInfo = result.putObject("serverInfo");
        serverInfo.put("name", "mini-qmd");
        serverInfo.put("version", "0.1.0");

        // 动态指令：描述可用集合和搜索能力
        result.put("instructions", buildInstructions());

        return successResponse(id, result);
    }

    /**
     * 构建动态指令 — 从实时索引状态生成服务器描述。
     * <p>
     * 注入 LLM system prompt，告诉 Agent 有哪些集合可用、怎么搜索。
     */
    private String buildInstructions() {
        var status = store.getStatus();
        var colls = store.listCollections();
        return """
                mini-qmd 搜索引擎 — 本地 RAG 搜索服务。

                可用集合: %s
                活跃文档: %d

                使用 query 工具进行混合搜索（BM25 + 向量 + 重排）。
                使用 search 工具进行快速关键词搜索。
                使用 get 工具获取单个文档内容。
                """.formatted(
                String.join(", ", colls),
                status.getOrDefault("activeDocuments", 0)
        );
    }

    // ─── tools/list ────────────────────────────────────

    private JsonNode handleToolsList(JsonNode id) {
        var tools = json.createArrayNode();

        // query 工具
        tools.add(buildTool("query", "混合搜索 — BM25 + 向量 + RRF + 重排", """
                {
                  "type": "object",
                  "properties": {
                    "query": {"type": "string", "description": "搜索查询"},
                    "limit": {"type": "integer", "description": "结果数", "default": 10}
                  },
                  "required": ["query"]
                }
                """));

        // get 工具
        tools.add(buildTool("get", "获取单个文档内容", """
                {
                  "type": "object",
                  "properties": {
                    "file": {"type": "string", "description": "文件路径或 docid"},
                    "maxLines": {"type": "integer", "description": "最大行数"}
                  },
                  "required": ["file"]
                }
                """));

        // status 工具
        tools.add(buildTool("status", "获取索引状态", """
                {
                  "type": "object",
                  "properties": {}
                }
                """));

        var result = json.createObjectNode();
        result.set("tools", tools);
        return successResponse(id, result);
    }

    // ─── tools/call ────────────────────────────────────

    private JsonNode handleToolsCall(JsonNode id, JsonNode params) {
        String toolName = params.path("name").asText("");
        var args = params.path("arguments");

        log.info("MCP tools/call: tool={}", toolName);

        return switch (toolName) {
            case "query" -> callQuery(id, args);
            case "get" -> callGet(id, args);
            case "multi_get" -> callMultiGet(id, args);
            case "status" -> callStatus(id);
            default -> errorResponse(id, -32602, "Unknown tool: " + toolName);
        };
    }

    private JsonNode callQuery(JsonNode id, JsonNode args) {
        String query = args.path("query").asText("");
        int limit = args.path("limit").asInt(10);

        var results = store.search(query, limit);
        var content = json.createArrayNode();

        var text = new StringBuilder();
        text.append("Found %d results for '%s':%n%n".formatted(results.size(), query));
        for (var r : results) {
            text.append("- [%.3f] %s — %s%n".formatted(
                    r.score(), r.document().displayPath(), r.document().title()));
        }

        var item = json.createObjectNode();
        item.put("type", "text");
        item.put("text", text.toString());
        content.add(item);

        var result = json.createObjectNode();
        result.set("content", content);
        return successResponse(id, result);
    }

    private JsonNode callGet(JsonNode id, JsonNode args) {
        String file = args.path("file").asText("");
        int fromLine = args.path("fromLine").asInt(0);
        int maxLines = args.path("maxLines").asInt(0);

        var doc = store.getByDocid(file);
        if (doc == null) doc = store.getByVirtualPath(file);
        if (doc == null) {
            // 尝试在所有集合中按路径查找
            var matches = store.multiGet(file, 0);
            if (!matches.isEmpty()) doc = matches.getFirst();
        }

        if (doc == null) {
            return textResult(id, "未找到文档: " + file);
        }

        String body = store.getBody(doc.collection(), doc.path(), fromLine, maxLines);
        if (body == null) body = doc.body();

        String header = "# %s\n路径: %s\n\n".formatted(doc.title(), doc.displayPath());
        return textResult(id, header + body);
    }

    private JsonNode callMultiGet(JsonNode id, JsonNode args) {
        String pattern = args.path("pattern").asText("");
        int maxBytes = args.path("maxBytes").asInt(65536);
        int maxLines = args.path("maxLines").asInt(0);

        var docs = store.multiGet(pattern, maxBytes);
        var sb = new StringBuilder();
        sb.append("找到 %d 个文档:\n\n".formatted(docs.size()));

        for (var doc : docs) {
            sb.append("── %s ──\n".formatted(doc.displayPath()));
            String body = doc.body();
            if (maxLines > 0) {
                String[] lines = body.split("\n", -1);
                body = String.join("\n",
                        java.util.Arrays.copyOfRange(lines, 0, Math.min(lines.length, maxLines)));
                if (lines.length > maxLines) body += "\n... (省略 %d 行)".formatted(lines.length - maxLines);
            }
            sb.append(body).append("\n\n");
        }
        return textResult(id, sb.toString());
    }

    private JsonNode callStatus(JsonNode id) {
        var status = store.getStatus();
        var text = new StringBuilder("Index status:\n");
        status.forEach((k, v) -> text.append("  %s: %d%n".formatted(k, v)));

        var item = json.createObjectNode();
        item.put("type", "text");
        item.put("text", text.toString());

        var content = json.createArrayNode();
        content.add(item);

        var result = json.createObjectNode();
        result.set("content", content);
        return successResponse(id, result);
    }

    // ─── JSON-RPC 工具方法 ─────────────────────────────

    private JsonNode buildTool(String name, String description, String inputSchemaJson) {
        try {
            var tool = json.createObjectNode();
            tool.put("name", name);
            tool.put("description", description);
            tool.set("inputSchema", json.readTree(inputSchemaJson));
            return tool;
        } catch (Exception e) {
            throw new RuntimeException("Failed to build tool schema", e);
        }
    }

    private ObjectNode successResponse(JsonNode id, JsonNode result) {
        var resp = json.createObjectNode();
        resp.put("jsonrpc", "2.0");
        if (id != null) resp.set("id", id);
        resp.set("result", result);
        return resp;
    }

    private ObjectNode errorResponse(JsonNode id, int code, String message) {
        var resp = json.createObjectNode();
        resp.put("jsonrpc", "2.0");
        if (id != null) resp.set("id", id);
        var error = resp.putObject("error");
        error.put("code", code);
        error.put("message", message);
        return resp;
    }

    /** 构建文本结果响应的便捷方法 */
    private JsonNode textResult(JsonNode id, String text) {
        var item = json.createObjectNode();
        item.put("type", "text");
        item.put("text", text);
        var content = json.createArrayNode();
        content.add(item);
        var result = json.createObjectNode();
        result.set("content", content);
        return successResponse(id, result);
    }

    private void sendError(JsonNode id, int code, String message) {
        try {
            writer.println(json.writeValueAsString(errorResponse(id, code, message)));
            writer.flush();
        } catch (Exception ignored) {}
    }
}
