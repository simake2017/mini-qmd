# 阶段 3 完成：Spring Boot WebFlux Server

## 架构

```
浏览器/Claude Desktop
    ↓ HTTP (port 8182)
Spring Boot WebFlux + Netty
    ├── SearchController (/api/*)
    └── McpController (/mcp, /health)
            ↓
DaemonIpcLlmSession (JSON-RPC stdio)
            ↓
qmd-engine-server (C++ daemon)
            ↓
llama.cpp + GGUF models
```

## 端点清单

### REST API

| Method | Path | 功能 | 示例 |
|--------|------|------|------|
| GET | `/health` | 健康检查 | `{"status":"ok","llm_available":true}` |
| GET | `/api/status` | 详细状态 | 模型加载状态、版本 |
| POST | `/api/embed` | 嵌入文本 | `{"text":"Hello","is_query":false}` → 768 维向量 |
| POST | `/api/rerank` | 重排打分 | `{"query":"...","document":"..."}` → score |
| POST | `/api/generate` | 文本生成 | `{"prompt":"...","max_tokens":100}` → text |
| GET | `/api/search` | 搜索（预留） | 待集成搜索引擎 |

### MCP HTTP

| Method | Path | 功能 |
|--------|------|------|
| POST | `/mcp` | JSON-RPC 2.0 |
| GET | `/health` | 健康检查 |

MCP 工具：
- `embed` — 嵌入文本
- `rerank` — 重排打分
- `generate` — 文本生成
- `search` — 混合搜索（预留）

## 关键组件

### LlmConfig（Spring @Configuration）
- `@PostConstruct`：启动 daemon + 加载 3 个模型
- `@PreDestroy`：关闭 daemon
- 容错：模型加载失败 warn 不阻塞启动

### SearchController（@RestController）
- `/api/embed` → `llmSession.embed()`
- `/api/rerank` → `llmSession.rerank()`
- `/api/generate` → `llmSession.generate()`
- 响应格式：`Mono<Map>` (WebFlux 反应式)

### McpController（@RestController）
- `POST /mcp` → JSON-RPC 2.0 路由
- 支持 `initialize`, `tools/list`, `tools/call`, `ping`
- 工具 schema 用 JSON Schema 定义

## 端到端验证

```bash
# 启动服务器
java -jar qmd-server-0.1.0.jar \
  --server.port=8182 \
  --qmd.daemon.path=../../cpp/build/server/qmd-engine-server

# 测试结果
=== Embed (REST) ===
dim=768, took=86ms, first_5=[-0.202, 0.035, 0.060, -0.015, 0.008]

=== Rerank (REST) ===
{"score":1.0, "took_ms":316}

=== MCP tools/call embed ===
dim=768, first_5=[-0.203, -0.020, -0.030, 0.023, 0.006]

=== Health ===
{"status":"ok","llm_available":true}
```

## 项目统计

| 指标 | 数值 |
|------|------|
| Spring Boot 源文件 | 4 个 |
| Spring Boot 代码行数 | ~450 行 |
| REST 端点 | 6 个 |
| MCP 工具 | 4 个 |
| 启动时间 | ~4.5s（含模型加载） |
| embed 延迟 | ~86ms（daemon 已预热） |

## 阶段 4 计划

1. **搜索引擎集成** — 将旧 monorepo 的 HybridSearch/DocumentStore 迁移到新模块
2. **YAML 配置** — 加载 `~/.config/qmd/index.yml`
3. **集合管理 API** — REST CRUD
4. **Token 级分块** — 嵌入前 tokenize + 截断
5. **GPU 探测** — 自动选择 GPU 层数
