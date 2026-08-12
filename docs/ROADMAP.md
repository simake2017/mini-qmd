# mini-qmd Roadmap

## 已完成（Phase 0-6）

### Phase 0: C++ 引擎基础
- [x] C++20 项目结构（CMake + llama.cpp subdirectory）
- [x] engine.h 公共 C API（FFI 友好，不透明句柄，错误码）
- [x] engine.cpp 实现（embed + token_count，L2 归一化）
- [x] qmd-cli 最小可用（embed + version 命令）
- [x] Java IpcLlmSession（子进程调用 C++ CLI，stdio 协议）

### Phase 1: C++ rerank + generate
- [x] C++ `qmd_rerank()` — Qwen3-Reranker cross-encoder
- [x] C++ `qmd_generate()` — 自回归生成 + grammar 约束
- [x] Java IPC 补全（rerank + generate）

### Phase 2: IPC Daemon
- [x] C++ `qmd-engine-server` — JSON-RPC 2.0 over stdio
- [x] 模型池（embed + reranker + generator）
- [x] Java `DaemonIpcLlmSession` — 长驻 daemon 连接
- [x] **20× 性能提升**（600ms → 31ms）

### Phase 3: Spring Boot WebFlux
- [x] Spring Boot 3.5.3 + WebFlux + Netty
- [x] REST API（embed/rerank/generate/search/status）
- [x] MCP HTTP Server（JSON-RPC 2.0）
- [x] LLM 自动启动 + 容错

### Phase 4: 代码迁移 + 搜索引擎
- [x] 多模块迁移（qmd-common/llm/store/search/mcp/server）
- [x] SearchConfig（DocumentStore + VectorStore + HybridSearch）
- [x] SearchController 接入 HybridSearch

### Phase 5: YAML 配置 + 管理 API
- [x] CollectionConfig + YamlConfigLoader
- [x] CollectionController（7 端点）
- [x] ContextController（3 端点）
- [x] Glob 模式修复

### Phase 6: MCP Search + GPU + Bench
- [x] MCP tools/call search 接入 HybridSearch
- [x] C++ detect_gpu + token_count
- [x] Java tokenCount IPC
- [x] qmd-bench 模块（P@K, R@K, MRR, NDCG@K）

---

## 待开发（按优先级排序）

### P1: 高优先级（核心优化）

#### 1.1 AST 分块（tree-sitter 集成）
**目标**：按函数/类边界切代码文件，提升代码搜索质量

**实现**：
- [ ] 添加 tree-sitter C++ binding（或 Java binding）
- [ ] 实现 AstChunker（支持 TypeScript/Python/Go/Rust/Java）
- [ ] 集成到 Chunker（auto 策略：代码文件用 AST，其他用 regex）
- [ ] C++ engine 新增 `ast_chunk` JSON-RPC method
- [ ] 测试：对比 regex vs AST 分块的搜索质量

**预估**：1-2 周

#### 1.2 多 Context 并行嵌入
**目标**：利用多核 CPU 并行嵌入，提升索引速度

**实现**：
- [ ] C++ daemon 支持多 embed context（`load_model` 新增 `parallel_contexts` 参数）
- [ ] `batch_embed` JSON-RPC method（一次传入多文本，并行推理）
- [ ] Java `DaemonIpcLlmSession.embedBatch()` 使用 batch API
- [ ] VectorStore.generateEmbeddings() 使用并行嵌入
- [ ] 性能测试：对比串行 vs 并行的嵌入速度

**预估**：1 周

#### 1.3 真实 GPU 探测 ✅
**目标**：自动检测 CUDA/Metal/Vulkan，推荐 GPU 层数

**实现**：
- [x] C++ `qmd_detect_gpu()` — ggml_backend API 集成
- [x] 检测 CUDA/Metal/Vulkan + VRAM + 推荐 GPU 层数
- [x] C++ daemon `detect_gpu` JSON-RPC method
- [x] Java `DaemonIpcLlmSession.detectGpu()`
- [x] LlmConfig 启动时自动探测 GPU
- [ ] `load_model` 新增 `auto_gpu` 参数（自动设置 GPU 层数）— 待扩展

**文件**：
- `cpp/engine/include/qmd/engine.h` — qmd_gpu_info_t + qmd_detect_gpu()
- `cpp/engine/src/engine.cpp` — ggml_backend 枚举实现
- `cpp/server/src/main.cpp` — detect_gpu handler
- `java/qmd-llm/src/main/java/dev/mini/qmd/llm/DaemonIpcLlmSession.java` — detectGpu()
- `java/qmd-server/src/main/java/dev/mini/qmd/server/config/LlmConfig.java` — 自动探测

### P2: 中优先级（体验优化）

#### 2.1 搜索结果摘要
**目标**：返回匹配片段的摘要 + 关键词高亮

**实现**：
- [ ] HybridSearch 新增 `snippet` 字段
- [ ] 实现 snippet extraction（从 body 中提取匹配 query 的片段）
- [ ] 关键词高亮（`<mark>` 标签或 `**bold**`）
- [ ] intent 参数影响 snippet 提取策略
- [ ] REST/MCP 响应包含 snippet

**预估**：3-5 天

#### 2.2 WebSocket 流式搜索
**目标**：实时推送搜索结果（边搜索边返回）

**实现**：
- [ ] Spring Boot WebSocket 端点（`/ws/search`）
- [ ] HybridSearch 改为 Flux<HybridResult> 流式返回
- [ ] 分阶段推送：BM25 结果 → 向量结果 → RRF 融合 → rerank 结果
- [ ] 前端 demo（简单 HTML + JS）

**预估**：1 周

#### 2.3 嵌入缓存
**目标**：缓存已计算的嵌入向量，避免重复计算

**实现**：
- [ ] SQLite 新增 `embedding_cache` 表（hash → float[]）
- [ ] VectorStore 嵌入前查缓存
- [ ] 缓存失效策略（模型变更时清除）
- [ ] `qmd cache clear` CLI 命令

**预估**：3-5 天

### P3: 低优先级（扩展功能）

#### 3.1 MCP Resource Template
**目标**：支持 `qmd://collection/path` 资源访问

**实现**：
- [ ] McpController 注册 resource template
- [ ] `resources/read` 方法返回文档内容
- [ ] 支持 line range 参数

**预估**：2-3 天

#### 3.2 查询扩展可视化
**目标**：展示 query expansion 的 lex/vec/hyde 变体

**实现**：
- [ ] HybridSearch 返回 `expandedQueries` 字段
- [ ] REST API 响应包含扩展详情
- [ ] 前端 demo 展示扩展过程

**预估**：2-3 天

#### 3.3 搜索结果解释（Explain）
**目标**：返回每个结果的得分明细（RRF 分项 + rerank 分）

**实现**：
- [ ] HybridSearch.HybridResult 已有 rrfScore/rerankScore
- [ ] 新增 `explain` 字段（包含 BM25 分、向量相似度、RRF 计算过程）
- [ ] REST API 新增 `?explain=true` 参数

**预估**：3-5 天

#### 3.4 多语言支持
**目标**：CJK 搜索优化 + 多语言分词

**实现**：
- [ ] CjkNormalizer 集成到 FTS5 索引
- [ ] 中文分词（jieba 或 ICU）
- [ ] 日文/韩文分词
- [ ] 测试：中英文混合搜索质量

**预估**：1-2 周

#### 3.5 分布式部署
**目标**：支持多节点部署（分片 + 复制）

**实现**：
- [ ] 集合分片（按 collection 分片到不同节点）
- [ ] 搜索结果合并（跨节点 RRF）
- [ ] gRPC 替代 stdio IPC（支持远程调用）
- [ ] Kubernetes Helm chart

**预估**：2-3 周

---

## 技术债务

### 高优先级
- [ ] Spring Boot 测试（QmdServerApplicationTest 因 Java 25 class format 问题被跳过）
- [ ] C++ 单元测试（Google Test 框架）
- [ ] CI/CD pipeline（GitHub Actions）

### 中优先级
- [ ] 代码审查 + 重构（重复代码提取）
- [ ] 日志规范化（结构化日志 + log level 配置）
- [ ] 错误码统一（C++ + Java 错误码映射）

### 低优先级
- [ ] 文档生成（Javadoc + Doxygen）
- [ ] 性能 profiling 工具集成
- [ ] 安全审计（SQL 注入、路径遍历等）

---

## 里程碑

| 里程碑 | 目标 | 预计完成 |
|--------|------|---------|
| **v0.1** | Phase 0-6 完成 | ✅ 已完成 |
| **v0.2** | AST 分块 + 多 context 并行 + GPU 探测 | 2-3 周 |
| **v0.3** | 搜索摘要 + WebSocket + 嵌入缓存 | 2-3 周 |
| **v0.4** | MCP resource + explain + 多语言 | 2-3 周 |
| **v1.0** | 分布式 + 生产就绪 | 4-6 周 |

---

## 贡献指南

### 开发流程
1. Fork 仓库
2. 创建 feature 分支（`feat/ast-chunking`）
3. 实现 + 测试
4. 提交 PR（附测试报告）

### 代码规范
- Java: Google Java Style Guide
- C++: Google C++ Style Guide
- 提交信息: `type(scope): description`（如 `feat(search): add AST chunking`）

### 测试要求
- 单元测试覆盖率 > 80%
- 集成测试覆盖核心流程
- Bench 评测指标不下降

---

## 联系方式

- GitHub Issues: bug 报告 + feature 请求
- GitHub Discussions: 技术讨论 + Q&A
- Email: [待添加]
