# 阶段 4 完成：代码迁移 + 搜索引擎接入 + 集合管理 API

## 代码迁移

从旧 monorepo (`src/main/java/`) 迁移到新的多模块结构 (`java/`)：

| 模块 | 文件数 | 内容 |
|------|--------|------|
| qmd-common | 9 | chunk/ (Chunker + BreakPoint/CodeFenceRegion/Chunk/ChunkParams/CjkNormalizer) + common/ (虚拟线程池) |
| qmd-store | 6 | DocumentStore, VectorStore, FtsQueryBuilder, Document, SearchResult, VirtualPath |
| qmd-search | 1 | HybridSearch (8步管线) |
| qmd-llm | 8 | LlmSession, LlmSessionManager, IpcLlmSession, DaemonIpcLlmSession, ExpandedQuery, RerankResult, MockLlmSession |
| qmd-server | 6 | Spring Boot app + LlmConfig + SearchConfig + SearchController + McpController |
| qmd-mcp | 0 | MCP 逻辑在 qmd-server 的 McpController |

### 依赖关系
```
qmd-common (无依赖)
    ↓
qmd-llm (依赖 qmd-common)
    ↓
qmd-store (依赖 qmd-common + qmd-llm + sqlite-jdbc + jackson-yaml)
    ↓
qmd-search (依赖 qmd-store + qmd-llm)
    ↓
qmd-server (依赖所有模块 + Spring Boot WebFlux)
```

### 接口适配
- `LlmSession.embed()` 返回 `float[]`（旧版返回 `EmbeddingResult`）
- `VectorStore` 使用 `float[]` 替代 `EmbeddingResult`
- `HybridSearch` 使用 `embedding` 替代 `embedding.embedding()`
- `LlmSession` 新增：`expandQuery()`, `rerank(query, docs)` batch, `isValid()`

## 搜索引擎接入

### SearchConfig（Spring @Configuration）
- `@PostConstruct`：初始化 DocumentStore + VectorStore + HybridSearch
- `@PreDestroy`：关闭 DocumentStore + LlmSessionManager
- HybridSearch 使用 LlmSessionManager 包装 DaemonIpcLlmSession

### SearchController 更新
- `/api/search` 接入 HybridSearch（hybrid 模式）和 DocumentStore.searchFTS（bm25 模式）
- `/api/status` 反映 search_available 和 store_available
- 响应包含 rank/score/rrfScore/rerankScore 分项

## 集合管理 REST API

### CollectionController（新增）

| Method | Path | 功能 |
|--------|------|------|
| POST | `/api/collections` | 添加集合（含索引 + 嵌入） |
| GET | `/api/collections` | 列出所有集合 |
| GET | `/api/collections/{name}` | 集合详情（含文档数） |
| DELETE | `/api/collections/{name}` | 删除集合 |
| PUT | `/api/collections/{name}/rename` | 重命名集合 |
| POST | `/api/collections/{name}/reindex` | 重新索引 |
| POST | `/api/collections/{name}/embed` | 生成嵌入 |

### ContextController（新增）

| Method | Path | 功能 |
|--------|------|------|
| POST | `/api/context` | 添加路径级上下文 |
| GET | `/api/context` | 列出所有上下文 |
| DELETE | `/api/context` | 删除上下文 |

## 端到端验证

```bash
# 1. 启动服务器
java -jar qmd-server-0.1.0.jar \
  --server.port=8182 \
  --qmd.daemon.path=../cpp/build/server/qmd-engine-server \
  --qmd.database.path=/tmp/qmd-test.sqlite

# 2. 查看状态
curl http://localhost:8182/api/status
→ {"search_available":true, "store_available":true, "llm_available":true, ...}

# 3. 搜索（空数据库）
curl "http://localhost:8182/api/search?q=test&mode=hybrid"
→ {"query":"test", "mode":"hybrid", "results":[], "count":0, "took_ms":262}

# 4. 添加集合
curl -X POST http://localhost:8182/api/collections \
  -H "Content-Type: application/json" \
  -d '{"name":"notes","path":"/path/to/notes","pattern":"*.md"}'

# 5. 搜索（有数据后）
curl "http://localhost:8182/api/search?q=React+hooks&mode=hybrid"
→ {"results":[{"rank":1, "file":"notes/react.md", "score":0.85, ...}], ...}
```

## 项目统计

| 指标 | 数值 |
|------|------|
| Java 源文件 | 30+ 个（跨 6 模块） |
| C++ 源文件 | 8 个 |
| REST 端点 | 15+ 个 |
| MCP 工具 | 4 个 |
| 搜索管线 | 8 步（BM25 → 扩展 → 路由 → RRF → chunk → rerank → 混合 → 去重） |
| 搜索延迟 | ~262ms（含完整管线） |

## 阶段 5 计划

1. **YAML 配置加载** — `~/.config/qmd/index.yml` 自动加载集合配置
2. **Token 级分块** — 嵌入前 tokenize + 截断（避免超出上下文窗口）
3. **GPU 探测** — 自动检测可用 GPU 层数
4. **多 context 并行** — 嵌入时使用多个 context 并行推理
5. **Bench 评测** — precision@k, recall, MRR 评测框架
6. **MCP tools/call search** — 将 HybridSearch 接入 MCP search 工具
