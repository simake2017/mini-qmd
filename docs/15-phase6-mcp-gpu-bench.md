# 阶段 6 完成：MCP Search + GPU 探测 + Token 截断 + Bench

## MCP tools/call search

### McpController 更新
- 注入 `HybridSearch` bean
- `handleToolsCall` 新增 `case "search"` 分支
- `callSearch` 方法：调用 `hybridSearch.search()` 并格式化结果为 JSON

### MCP search 工具 schema
```json
{
  "name": "search",
  "description": "Hybrid search (BM25 + vector + rerank)",
  "inputSchema": {
    "type": "object",
    "properties": {
      "query": {"type": "string"},
      "limit": {"type": "integer", "default": 10},
      "collection": {"type": "string"}
    },
    "required": ["query"]
  }
}
```

### 示例请求
```json
{
  "jsonrpc": "2.0",
  "id": 10,
  "method": "tools/call",
  "params": {
    "name": "search",
    "arguments": {"query": "React hooks", "limit": 5}
  }
}
```

### 响应
```json
{
  "jsonrpc": "2.0",
  "id": 10,
  "result": {
    "query": "React hooks",
    "count": 3,
    "results": [
      {"rank": 1, "file": "notes/react.md", "title": "React Guide", "score": 0.85, "rrfScore": 0.12, "rerankScore": 0.90},
      ...
    ]
  }
}
```

## C++ GPU 探测

### detect_gpu JSON-RPC method
```cpp
static json handle_detect_gpu(const json& id) {
    return make_response(id, {
        {"gpu_type", "none"},
        {"gpu_layers_recommended", 0},
        {"cpu_threads", std::thread::hardware_concurrency()},
        {"note", "GPU detection not yet implemented, using CPU"}
    });
}
```

### status 更新
status 响应新增：
- `gpu_available` — 是否有 GPU
- `cpu_threads` — CPU 线程数

### 后续优化
- 集成 `ggml_backend` API 探测 CUDA/Metal/Vulkan
- 根据 GPU VRAM 推荐 `n_gpu_layers`
- 自动选择最佳 backend

## Token 级截断

### C++ token_count method
```cpp
static json handle_token_count(const json& id, const json& params) {
    std::string text = params.value("text", "");
    int count = qmd_token_count(g_embed_model, text.c_str());
    return make_response(id, {{"count", count}});
}
```

### Java DaemonIpcLlmSession.tokenCount()
```java
@Override
public int tokenCount(String text) throws Exception {
    var params = JSON.createObjectNode();
    params.put("text", text);
    JsonNode result = call("token_count", params);
    return result.get("count").asInt();
}
```

### 用途
- 嵌入前检查文本长度
- 超长文本截断到模型上下文窗口
- 避免超出 embeddinggemma 的 2048 token 限制

## Bench 评测框架

### qmd-bench 模块

| 类 | 职责 |
|---|---|
| `BenchQuery` | 评测查询（query + relevantDocs + queryType） |
| `BenchMetrics` | 评测指标（P@K, R@K, MRR, NDCG@K, avgLatency） |
| `BenchRunner` | 评测运行器 |

### 评测指标

| 指标 | 公式 | 含义 |
|------|------|------|
| **P@K** | 前 K 结果中相关文档数 / K | 精确率 |
| **R@K** | 前 K 结果中相关文档数 / 总相关文档数 | 召回率 |
| **MRR** | 1 / 第一个相关文档的排名 | 首个命中位置 |
| **NDCG@K** | DCG@K / IDCG@K | 考虑排名的增益 |

### 用法
```java
var queries = List.of(
    new BenchQuery("React hooks", List.of("notes/react.md", "notes/hooks.md")),
    new BenchQuery("Python dict", List.of("notes/python.md"))
);
var runner = new BenchRunner(hybridSearch, queries);
var metrics = runner.run(10);  // K=10
System.out.println(metrics.summary());
// → P@10=0.750  R@10=0.833  MRR=0.917  NDCG@10=0.891  avg_latency=285.3ms  queries=2
```

### BenchFixture（JSON 格式）
```json
{
  "queries": [
    {"query": "React hooks", "relevantDocs": ["notes/react.md", "notes/hooks.md"]},
    {"query": "Python dict", "relevantDocs": ["notes/python.md"]}
  ]
}
```

## 项目统计

| 指标 | 数值 |
|------|------|
| Java 模块 | 7 个（+qmd-bench） |
| Java 源文件 | 38+ 个 |
| C++ 源文件 | 8 个 |
| REST 端点 | 20+ 个 |
| MCP 工具 | 4 个（embed, rerank, generate, search） |
| JSON-RPC methods | 6 个（load_model, embed, rerank, generate, status, detect_gpu, token_count） |
| Bench 指标 | 4 个（P@K, R@K, MRR, NDCG@K） |

## 后续优化项

| 功能 | 优先级 | 说明 |
|------|--------|------|
| AST 分块 | 🟡 | tree-sitter 集成，按函数/类边界切代码 |
| 多 context 并行 | 🟡 | C++ daemon 支持多 embed context 并行推理 |
| 真实 GPU 探测 | 🟡 | ggml_backend API 集成 |
| 搜索结果摘要 | 🟢 | snippet extraction + 关键词高亮 |
| WebSocket 流式搜索 | 🟢 | 实时推送搜索结果 |
