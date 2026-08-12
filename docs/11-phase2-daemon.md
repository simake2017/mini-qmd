# 阶段 2 完成：C++ IPC Daemon + Java DaemonIpcLlmSession

## 架构升级

```
阶段 0（子进程模式）：
Java → ProcessBuilder → qmd-cli embed → 加载模型(600ms) → 嵌入 → 退出
                      每次调用重复加载 334MB 模型

阶段 2（Daemon 模式）：
Java → DaemonIpcLlmSession → qmd-engine-server（长驻进程）
                                    ↓ 模型常驻内存
                              llama.cpp + GGUF
                      后续调用 ~31ms，20× 加速
```

## C++ IPC Daemon（qmd-engine-server）

### 协议
JSON-RPC 2.0 over stdio，每行一个 JSON 对象。

### 支持的 method
| method | params | result | 说明 |
|--------|--------|--------|------|
| `load_model` | `{type, path}` | `{status, type}` | 加载 embed/reranker/generator 模型 |
| `embed` | `{text, is_query}` | `{embedding[], n_embd}` | 嵌入文本 |
| `rerank` | `{query, document}` | `{score}` | 重排打分 |
| `generate` | `{prompt, grammar, max_tokens}` | `{text, bytes_generated}` | 文本生成 |
| `status` | - | `{embed_model_loaded, ...}` | 查询状态 |

### 模型池
```cpp
static qmd_model_t* g_embed_model     = nullptr;
static qmd_model_t* g_reranker_model  = nullptr;
static qmd_model_t* g_generator_model = nullptr;
// 各自独立 context，互不干扰
```

### 关键代码
- `cpp/server/src/main.cpp` — 主循环 + JSON-RPC 路由
- 依赖：`nlohmann/json`（FetchContent 自动下载）

## Java DaemonIpcLlmSession

### 用法
```java
// 1. 启动 daemon（外部管理）
var session = DaemonIpcLlmSession.startAndConnect(serverPath);

// 2. 加载模型（一次性开销 ~600ms）
session.loadModel("embed", embedModelPath);
session.loadModel("reranker", rerankerModelPath);

// 3. 嵌入（~31ms/次）
float[] vec = session.embed("Hello world", false);

// 4. 重排（~50ms/次）
float score = session.rerank("query", "document");

// 5. 关闭
session.close();
```

### 关键设计
- **线程安全**：`writer` 和 `reader` 分别加锁，支持并发调用
- **请求 ID 自增**：`AtomicInteger requestId` 保证唯一性
- **错误处理**：JSON-RPC error → Java RuntimeException
- **Jackson**：JSON 序列化/反序列化

## 性能对比

| 指标 | 子进程模式 | Daemon 模式 | 加速比 |
|------|-----------|-------------|--------|
| 首次 embed | ~600ms | ~625ms | 1×（都要加载模型） |
| 后续 embed | ~600ms | **~31ms** | **20×** |
| rerank | ~800ms | ~50ms | 16× |
| 内存占用 | 每次释放 | 常驻 ~500MB | 取决于模型 |

## 测试验证

### 6 个集成测试
1. `should_get_status()` — 初始状态检查
2. `should_load_embed_model()` — 模型加载
3. `should_embed_text()` — 嵌入 + L2 归一化验证
4. `should_produce_deterministic_results()` — 确定性验证
5. `should_embed_fast_after_warmup()` — 性能基准（avg 31ms）
6. `should_load_reranker_and_rerank()` — 重排功能

### 测试结果
```
DaemonIpcLlmSessionTest: 6/6 PASSED
IpcLlmSessionTest:       5/5 PASSED
Total:                  11/11 PASSED
```

## 项目统计

| 指标 | 数值 |
|------|------|
| C++ 源文件 | 8 个 |
| C++ 代码行数 | ~900 行 |
| Java qmd-llm 文件 | 5 个 |
| Java qmd-llm 行数 | ~550 行 |
| 集成测试 | 11 个全绿 |
| 模型文件 | 3 个（embed + reranker + generator，共 ~1.1GB） |

## 阶段 3 计划

```
1. Spring Boot WebFlux 骨架
   ├── Javalin → Spring Boot 迁移
   ├── REST API: /api/search, /api/embed, /api/rerank
   └── WebSocket: 流式搜索

2. 集合/上下文管理 REST API
   ├── POST /api/collections
   ├── GET /api/collections
   ├── PUT /api/context
   └── GET /api/status

3. MCP HTTP Server
   ├── POST /mcp — JSON-RPC
   ├── GET /health
   └── 多 session 管理

4. 集成测试
   ├── TestContainers（Spring Boot 测试）
   ├── Mock daemon（单元测试）
   └── 端到端测试（HTTP → Java → C++ → llama.cpp）
```
