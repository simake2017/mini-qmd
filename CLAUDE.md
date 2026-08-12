# mini-qmd：QMD 核心 AI 搜索能力最小还原

## 项目目标
用"最小还原 + 对照源码"方法论，逐个还原 QMD（Query Markup Documents）的核心 RAG 搜索管线。
**总目标：深入掌握 AI 搜索全链路（分块→嵌入→检索→融合→重排→查询扩展→MCP），
通过亲手用 Java 25 重写理解每个环节的算法原理与工程取舍。**
QMD 源码在 `/home/magene/runtime/ai/qmd`（main 分支），一切疑问以真实源码为准。
本项目**不是**造一个生产搜索引擎：价值在"亲手重写 + 单元测试 + 与真实源码对照"。
方法论同作者已完成的 mini-k8s 项目（`/home/magene/runtime/goproject/mini-k8s`）。

## 参考源码（对照基准）
- QMD main 分支：`/home/magene/runtime/ai/qmd`
- 每个模块动手前，先读真实源码对应文件，建立"真实实现 → 最小版"对照关系
- QMD 源码 ~16000 行 TypeScript：只用 rg 精确定位相关函数，禁止整文件扫描；
  node_modules/ dist/ 不读

## 技术栈
- **Java 25**（LTS）：record、sealed interface、pattern matching、text block、virtual thread
- **Project Reactor**：`Mono<T>` / `Flux<T>` 流式风格，对标 QMD 的 async/await + Promise.all
- **sqlite-jdbc**（xerial）：SQLite FTS5 + WAL 模式
- **sqlite-vec**：通过 JNI 或扩展加载，向量相似度搜索
- **llama.cpp Java 绑定**：通过 Panama FFM API（Java 22+）调用本地 GGUF 模型，
  或用现有 Java binding（如 `llama-java`/`koboldcpp-java`）
- **Jackson YAML**：配置文件解析
- **JUnit 5 + AssertJ**：测试框架
- **Gradle Kotlin DSL**：构建工具

## 虚拟线程池模式（沿用用户 camel 项目设计）

包路径：`dev.mini.qmd.common`

**VirtualThreadLimiterExecutor**：Semaphore 限并发 + LinkedBlockingQueue 背压 +
Platform Thread 调度 + Virtual Thread 执行

**VirtualExecutorManager**：5 档单例
| 档位 | 并发 | 用途 |
|------|------|------|
| C10 | 10 | SQLite DB 写入（WAL 并发有限） |
| C15 | 15 | 默认 / 通用业务 |
| C25 | 25 | LLM 批量嵌入 / RPC |
| C50 | 50 | 文件扫描 / 批量分块 |
| C100 | 100 | 日志 / 通知 |

**VirtualFluxUtil**：桥接 ExecutorService → Reactor Scheduler
```java
// 用法示例
Flux.fromIterable(chunks)
    .parallel(25)
    .runOn(VirtualFluxUtil.S_C25)
    .concatMap(chunk -> embedChunk(chunk))
    .sequential();
```

## Java 25 特性规范

| 特性 | 使用场景 |
|------|---------|
| **record** | BreakPoint, CodeFenceRegion, Chunk, SearchResult, ExpandedQuery 等不可变数据 |
| **sealed interface** | SearchSource(fts/vec/hybrid), BreakType 层级, LLM 结果类型 |
| **pattern matching** | `instanceof` 解构、`switch` 模式匹配替代 if-else 链 |
| **text block** | SQL 语句、FTS5 查询模板、MCP JSON-RPC 报文 |
| **virtual thread** | 所有 IO 操作，通过 VirtualExecutorManager 限流 |
| **structured concurrency** | 搜索管线并行扇出（`StructuredTaskScope`，preview API） |

## Reactor 映射规则（TypeScript → Java）

| TS 模式 | Java Reactor 等价 |
|---------|------------------|
| `Promise<T>` / `async` | `Mono<T>` |
| `Promise.all([...])` | `Flux.fromIterable(list).flatMap(Mono::from).collectList()` |
| `Promise.allSettled([...])` | `Flux.fromIterable(...).flatMap(...onErrorResume)` |
| `AbortController` / signal | `Disposable` + `Cancellable` / `Flux.timeout()` |
| `withLLMSession(fn)` | `Flux.usingWhen(acquire, fn, Session::release)` |
| `EventEmitter` | `Sinks.Many<T>` / `Flux.create(sink -> ...)` |
| `setTimeout` 惰性清理 | `Schedulers.parallel().schedule()` / `Flux.timeout()` |
| `Map` 缓存 | `ConcurrentHashMap` + Caffeine TTL |
| `async function*` 生成器 | `Flux<T>` + `Flux.create()` 逐步 push |
| `stream.pipe(transform)` | `Flux.map()` / `.flatMap()` / `.concatMap()` |

**编码风格要求**：
- 所有 IO 操作返回 `Mono<T>` 或 `Flux<T>`，不用 `CompletableFuture`
- 用 `Flux.usingWhen` 管理 LLM session 等有限资源的生命周期
- 批量嵌入用 `Flux.fromIterable(chunks).bufferTimeout(32, Duration.ofSeconds(5))`
- 搜索管线用 `Flux.merge` 并行 + `Flux.concatMap` 保序
- 错误恢复用 `.onErrorResume` / `.retryWhen(Retry.backoff(3, Duration.ofSeconds(1)))`
- 进度回调用 `Sinks.Many<ProgressEvent>` 发布
- 尽量用 virtual thread（`Schedulers.boundedElastic()` 底层已是 VT）处理阻塞 IO

## 对象模型（核心数据结构）

| 实体 | 字段 | 对应 QMD 类型 |
|------|------|--------------|
| **Document** | `hash(SHA-256)`, `collection`, `path`, `title`, `body`, `modifiedAt`, `docid`, `active` | `DocumentResult` |
| **Chunk** | `hash`, `seq`, `pos`, `text`, `embedding(float[])` | 分块结果 + `content_vectors` |
| **SearchResult** | `document`, `score`, `source(fts/vec/hybrid)`, `chunkPos` | `SearchResult` |
| **ExpandedQuery** | `type(lex/vec/hyde)`, `query` | `ExpandedQuery` |
| **BreakPoint** | `pos`, `score`, `type(h1/h2/.../blank/list)` | `BreakPoint` |
| **Collection** | `name`, `path`, `pattern`, `ignorePatterns`, `context`, `updateCmd` | `NamedCollection` |
| **RerankResult** | `documents: List<RerankDoc>` (doc + score) | `RerankResult` |

## 七个还原单元（按顺序做，每完成一个停下来让我验收）

### 单元 1：分块引擎 —— 文档切分是一切 RAG 的基础
**目标**：实现智能文档分块，理解"分块质量直接决定搜索质量"

**核心实现**：
- **正则断点扫描**（`scanBreakPoints`）：H1=100分, H2=90, H3=80, 代码块=80, H4=70, HR=60,
  空行=20, 列表=5, 换行=1 — 对照 `src/store.ts` BREAK_PATTERNS
- **代码围栏保护**（`findCodeFences`）：``` 围栏内不允许切分
- **最佳切分点选择**（`findBestCutoff`）：在 `[target - window, target]` 窗口内搜索断点，
  用**平方距离衰减** `multiplier = 1.0 - (distance/window)² × 0.7`，最终分 = 断点分 × 衰减
- **分块参数**：900 token/chunk、15% overlap（135 token）、200 token 搜索窗口
- **token 精确分块**（`chunkDocumentByTokens`）：先用字符估算（avgCharsPerToken=3），
  tokenize 后校准，超长时按实际比例重切
- **CJK 规范化**：中日韩字符加空格分隔，兼容 FTS5 `unicode61` 分词器

**对照源码**：`src/store.ts` 第 95-330 行（断点/分块函数），`src/ast.ts` 全文（AST 分块）
**明确不做**：tree-sitter AST 分块（留单元 7 可选扩展）
**测试要求**：
- 纯英文 markdown：heading 边界切分正确性
- 含代码块的文档：不在 ``` 内切分
- CJK 混合文本：规范化后分块
- 超长无断点文本：退化切分不死循环
- 对照 QMD 同文档的 chunk 结果做 diff

### 单元 2：存储层 —— SQLite 内容寻址 + FTS5 全文检索
**目标**：建数据库 schema，实现 BM25 关键词搜索，理解"倒排索引 + 评分归一化"

**核心实现**：
- **数据库 schema**（6 张表）：
  - `content(hash PK, doc, created_at)` — 内容寻址，SHA-256 去重
  - `documents(id PK, collection, path, title, hash FK, modified_at, active)` — 文件→内容映射
  - `documents_fts` — FTS5 虚表，`tokenize='porter unicode61'`，列：filepath/title/body
  - `content_vectors(hash, seq, pos, model, embed_fingerprint, ...)` — 嵌入元数据
  - `collections(name PK, path, pattern, ...)` — 集合配置
  - `store_config(key PK, value)` — KV 元数据
- **索引管线**（`reindexCollection`）：
  - `Files.walk()` + glob 过滤 → SHA-256 哈希 → 与 DB diff（新增/更新/删除/未变）
  - Reactor 流：`Flux.from(fileWalk).map(sha256).flatMap(diffAndUpsert)`
- **BM25 搜索**（`searchFTS`）：
  - 查询解析：引号短语、否定(`-term`)、CJK 字符空格化
  - **CTE 强制 FTS5 先行**：`WITH fts AS (SELECT ... FROM documents_fts WHERE ...) SELECT ... JOIN fts`
    — 防止 SQLite 优化器放弃 FTS 索引
  - BM25 权重：`bm25(documents_fts, 1.5, 4.0, 1.0)` — filepath=1.5, title=4.0, body=1.0
  - **分数归一化**：`|bm25| / (1 + |bm25|)` 映射到 [0,1)
- **文件收集**（`fastGlob` → Java `Files.walk` + `PathMatcher`）
- **WAL 模式 + busy_timeout = 120s**

**对照源码**：`src/store.ts` 第 549-1100 行（DB 初始化），第 1366-1700 行（reindex），
搜索相关函数
**明确不做**：sqlite-vec 向量表（单元 3）
**测试要求**：
- 索引 10 个 markdown 文件 → DB 正确写入
- BM25 查询返回合理排序
- 修改文件重新索引 → 只更新变化的
- CJK 搜索正确性
- 分数归一化在 [0,1) 范围

### 单元 3：向量嵌入 + 语义搜索 —— 让搜索"理解意思"
**目标**：接入本地嵌入模型，实现向量相似度搜索，理解"embedding + cosine distance"

**核心实现**：
- **llama.cpp 绑定**（Panama FFM 或 JNI）：
  - 加载 GGUF 模型：`embeddinggemma-300M-Q8_0.gguf`（默认）
  - GPU 探测 → fallback 链：`auto → metal/vulkan/cuda → CPU`
  - 上下文大小：`EMBED_CONTEXT_SIZE = 2048`
- **LLM 会话管理**（`LLMSessionManager`）：
  - 引用计数：`AtomicInteger activeSessions` + `AtomicInteger inFlightOps`
  - `Flux.usingWhen(acquireSession, fn, releaseSession)` 生命周期管理
  - 惰性加载 + 5 分钟不活动驱逐上下文（保留模型）
  - `canUnload()` = sessions==0 && ops==0
- **嵌入格式化**（模型特定模板）：
  - embeddinggemma：query → `"task: search result | query: {q}"`，doc → `"title: {t} | text: {text}"`
  - Qwen3-Embedding：query → `"Instruct: ...\nQuery: {q}"`，doc → 原文
- **截断逻辑**：tokenize → 超 `min(contextSize, trainContextSize)` 则 detokenize 截断（留 4 token BOS/EOS）
- **批量嵌入**：
  ```java
  Flux.fromIterable(chunks)
      .bufferTimeout(32, Duration.ofSeconds(5))  // 子批次 32
      .concatMap(batch -> embedBatch(batch)
          .onErrorResume(e -> Flux.fromIterable(batch).concatMap(this::embedSingle)))  // 失败降级单条
  ```
- **向量存储**（sqlite-vec）：
  - `vec0(hash_seq TEXT PK, embedding float[N] distance_metric=cosine)`
  - **两步查询**（sqlite-vec 不支持 JOIN）：
    1. `SELECT hash_seq, distance FROM vectors_vec WHERE embedding MATCH ? AND k = ?`
    2. JOIN `content_vectors` + `documents` 取元数据
  - 分数 = `1 - cosine_distance`

**对照源码**：`src/llm.ts` 全文（LLM 层），`src/store.ts` 向量搜索 + 嵌入生成函数
**明确不做**：多模型并行加载、模型热切换
**测试要求**：
- 同文本两次嵌入 → 向量相同（确定性）
- 语义相近文本 → cosine distance 小
- 批量嵌入 → 子批次失败降级单条不崩
- 会话生命周期 → 引用计数正确归零

### 单元 4：混合搜索 + RRF 融合 —— 关键词与语义的最佳结合
**目标**：实现 BM25 + 向量搜索 + Reciprocal Rank Fusion，理解"为什么需要融合"

**核心实现**：
- **Reciprocal Rank Fusion**（RRF）：
  - 公式：`score(file) = Σ weight_i / (k + rank_i)`，k=60
  - **Top-rank 加分**：rank 1 → +0.05，rank 2-3 → +0.02
  - **位置感知权重**：原始查询列表 2.0×，扩展查询列表 1.0×
  - Reactor 实现：多路搜索结果 → `Flux.merge(ftResults, vecResults)` → groupBy(file) →
    reduce 累加 RRF 分
- **混合查询管线**（`hybridQuery`，8 步）：
  1. BM25 探测 → 强信号绕过（score≥0.85 且 top1-top2 gap≥0.15 且无 intent）
  2. 查询扩展（单元 5 实现，此处留接口）
  3. 路由搜索：lex→FTS，vec/hyde→embed→向量搜索
  4. RRF 融合 → 截取 top 40 候选
  5. **对每个候选做 chunkDocument** → 选最佳 chunk（关键词重叠评分）
  6. 重排序 chunks（单元 5 实现，此处留接口）
  7. **位置感知分数混合**：
     - rank 1-3：`0.75 × rrfScore + 0.25 × rerankScore`
     - rank 4-10：`0.60 × rrfScore + 0.40 × rerankScore`
     - rank 11+：`0.40 × rrfScore + 0.60 × rerankScore`
  8. 按文件去重 → 过滤 minScore → 截取 limit

**对照源码**：`src/store.ts` 的 `hybridQuery`、`reciprocalRankFusion`、`searchFTS`、`searchVec`
**明确不做**：查询扩展和重排的具体 LLM 调用（单元 5）
**测试要求**：
- 纯 BM25 vs 纯向量 vs 混合 → 混合覆盖最全
- RRF 公式正确性（手算对比）
- 强信号绕过 → BM25 高分时不调用嵌入
- 位置感知混合 → top 结果不被 reranker 翻转

### 单元 5：LLM 查询扩展 + 重排序 —— 用 AI 提升搜索质量
**目标**：接入生成模型做查询扩展，接入 reranker 做精排，理解"LLM 增强的代价与收益"

**核心实现**：
- **查询扩展**（`expandQuery`）：
  - 使用**受限 grammar** 强制结构化输出：
    ```
    root ::= line+
    line ::= type ": " content "\n"
    type ::= "lex" | "vec" | "hyde"
    ```
  - 生成参数：`maxTokens=600, temp=0.7, topP=0.8, topK=20, repeatPenalty(presence=0.5, lastN=64)`
  - 后处理：过滤不含原始查询词的条目，失败时 fallback 到合成 `[hyde, lex, vec]`
  - 模型：`qmd-query-expansion-1.7B-Q4_K_M.gguf`（默认）
- **重排序**（`rerank`）：
  - 模型：`Qwen3-Reranker-0.6B-Q8_0.gguf`
  - 文档 tokenize → 截断到 `RERANK_CONTEXT_SIZE(4096) - TEMPLATE_OVERHEAD(512) - queryTokens`
  - **去重**：相同文本只打一次分，结果映射回去
  - **并行打分**：按 ~10 doc/context 分组，多 context 并行
  - 候选上限：`RERANK_CANDIDATE_LIMIT = 40`
- **完整管线串联**：把单元 4 留的接口接上 LLM 实现

**对照源码**：`src/llm.ts` 的 `expandQuery`、`rerank`、`withLLMSession`，
`src/store.ts` 的 `hybridQuery` 完整 8 步
**明确不做**：grammar 编译优化（直接用 llama.cpp 的 grammar 能力）
**测试要求**：
- 查询扩展 → 返回 lex/vec/hyde 三类变体
- 重排序 → 相关文档分 > 不相关
- 去重 → 10 条里 5 条相同文本只算 5 次
- 端到端 → 同查询 hybridQuery 比纯 BM25 准确率提升

### 单元 6：MCP 服务器 —— AI Agent 的工具接口
**目标**：实现 MCP 协议服务器，理解"AI Agent 如何通过标准协议发现和调用工具"

**核心实现**：
- **MCP 协议**（Model Context Protocol）：
  - JSON-RPC 2.0 over stdio / HTTP
  - 工具注册 + schema 描述 → Agent 自主发现可用工具
  - 资源模板：`qmd://{+path}` 只读文档访问
- **四个 MCP 工具**：
  | 工具 | 参数 | 功能 |
  |------|------|------|
  | `query` | query, searches, limit, minScore, intent, rerank | 主搜索（自动扩展或类型化子查询） |
  | `get` | file, fromLine, maxLines, lineNumbers | 单文档检索 |
  | `multi_get` | pattern, maxLines, maxBytes, lineNumbers | 批量检索（glob 或逗号列表） |
  | `status` | 无 | 索引健康状态 |
- **两种传输**：
  1. **stdio**：默认，Claude Desktop / IDE 集成用
  2. **Streamable HTTP**：`POST /mcp`（JSON-RPC + session）、`POST /query`（REST 直调）、
     `GET /health`
- **动态指令**（`buildInstructions`）：从实时索引状态生成服务器描述 → 注入 LLM system prompt
- **Session 管理**：每个客户端独立 `McpServer` + transport，共享 `Store`

**对照源码**：`src/mcp/server.ts` 全文，`src/cli/qmd.ts` 的 MCP 启动逻辑
**实现方式**：可用 `spring-ai-mcp` 或直接 JSON-RPC + WebFlux
**明确不做**：MCP 资源订阅（subscription）、sampling
**测试要求**：
- stdio 模式：JSON-RPC initialize → tools/list → tools/call 全流程
- HTTP 模式：REST `/query` 返回正确结果
- 动态指令 → 包含当前 collection 名称和嵌入状态
- 并发客户端 → session 隔离

### 单元 7：SDK + CLI + 可选扩展 —— 完整体验
**目标**：封装公共 API，实现命令行，补全可选项

**核心实现**：
- **QMDStore SDK**（公共 API facade）：
  ```java
  public interface QmdStore extends AutoCloseable {
      Flux<SearchResult> search(String query, SearchOptions opts);
      Mono<String> get(String file, GetOptions opts);
      Flux<DocumentResult> multiGet(String pattern, MultiGetOptions opts);
      Mono<Void> addCollection(CollectionConfig config);
      Mono<Void> update();          // reindex + embed
      Mono<StatusInfo> getStatus();
  }
  ```
- **CLI**（picocli）：对标 QMD 的全部子命令
  - `collection add/list/remove/rename`
  - `search` / `query` / `vsearch`
  - `get` / `multi-get`
  - `embed` / `update` / `status` / `doctor`
  - `mcp` (stdio/HTTP/daemon)
- **可选扩展**（挑感兴趣的做）：
  - **AST 分块**：用 tree-sitter Java binding，按函数/类/导入边界切代码文件
  - **HyDE**（Hypothetical Document Embeddings）：LLM 生成假设答案 → 嵌入 → 向量搜索
  - **Embedding 指纹**：模型版本追踪，换模型后自动重嵌入
  - **评分解释**（explain）：返回每个结果的 RRF 分项、rerank 分、chunk 来源

**对照源码**：`src/index.ts`（SDK），`src/cli/qmd.ts`（CLI），`src/ast.ts`（AST 分块）
**测试要求**：
- CLI 端到端：建索引 → 搜索 → 检索 → 状态
- SDK API 调用 → 与 CLI 结果一致
- 可选扩展各自独立测试

## 端到端验收（七单元完成后）
```
qmd collection add ~/notes --name mynotes
  → reindex（扫描 + SHA-256 + 分块入库）
  → embed（批量嵌入 → sqlite-vec）
qmd query "如何配置 React hooks"
  → BM25 探测 → 查询扩展（lex/vec/hyde）
  → 并行 FTS + 向量搜索 → RRF 融合 top 40
  → chunkDocument 选最佳块 → Qwen3-Reranker 精排
  → 位置感知混合 → 返回排序结果
qmd mcp --http --port 8181
  → Claude Desktop 连入 → tools/list → 调用 query 工具 → 返回结果
```

## 工程约定
- 目录结构：
  ```
  mini-qmd/
  ├── build.gradle.kts
  ├── src/main/java/dev/mini/qmd/
  │   ├── chunk/          # 单元1：分块引擎
  │   ├── store/          # 单元2：存储层（DB + FTS5 + reindex）
  │   ├── llm/            # 单元3：LLM 绑定（llama.cpp + 嵌入 + 会话管理）
  │   ├── search/         # 单元4：混合搜索 + RRF
  │   ├── rerank/         # 单元5：查询扩展 + 重排序
  │   ├── mcp/            # 单元6：MCP 服务器
  │   ├── sdk/            # 单元7：公共 API
  │   └── cli/            # 单元7：命令行
  ├── src/test/java/      # 对应测试（与 main 同构目录）
  └── docs/               # 每单元一个 .md 技术文档
  ```

### 代码质量四项铁律（每条代码必须同时满足）

**① 代码注释（写给人看的，不是翻译代码）**
- 每个 `public` / `protected` 方法必须有 Javadoc：说明 **做什么、为什么这样做、对应 QMD 哪个函数**
- 关键算法内用行内注释解释 **"为什么"** 而非 **"是什么"**
  - ❌ `// 循环遍历断点列表`
  - ✅ `// 平方衰减：远处的断点（如 H1）仍可击败近处的弱断点（如空行）`
- Reactor 链路每步加 `.checkpoint("步骤名")` 标注语义
- 常量必须注释来源：`// 来自 QMD store.ts CHUNK_SIZE_TOKENS = 900`
- 对照注释格式：`// @see qmd:src/store.ts:findBestCutoff — 平方距离衰减`

**② 日志打印（SLF4J + Logback，结构化日志）**
- 使用 `@Slf4j`（Lombok）或 `LoggerFactory.getLogger(Xxx.class)`
- 日志级别规范：
  | 级别 | 场景 | 示例 |
  |------|------|------|
  | ERROR | 不可恢复错误 | 模型加载失败、DB 损坏 |
  | WARN | 可降级/跳过 | 批量嵌入降级单条、GPU 不可用回退 CPU |
  | INFO | 关键流程节点 | 索引开始/完成、搜索管线各阶段耗时、LLM 会话生命周期 |
  | DEBUG | 算法细节 | 断点评分、RRF 分项、chunk 选中原因、BM25 原始分 |
  | TRACE | 逐条数据 | 每个 chunk 的嵌入向量前 5 维、每文档 rerank 分 |
- 搜索管线必须有 **耗时日志**：`"FTS search: 12ms, vec search: 45ms, RRF: 2ms, rerank: 180ms, total: 241ms"`
- 嵌入管线必须有 **进度日志**：`"Embedding batch 3/15: 32 chunks, 2.1s, avg 66ms/chunk"`
- 日志参数用 `{}` 占位符（SLF4J 风格），不用字符串拼接
- Reactor 链路用 `doOnSubscribe` / `doOnComplete` / `doOnError` 打日志

**③ 测试用例（JUnit 5 + AssertJ，table-driven 风格）**
- 每个单元测试文件与实现文件 **同构**：`ChunkerTest` ↔ `Chunker`
- 测试方法命名：`should_行为_when_条件()` 或 `行为_when_条件()`
- **table-driven 模式**（参数化测试）：
  ```java
  @ParameterizedTest(name = "{0}")
  @CsvSource({
    "'H1 heading',  '# Title\nBody',     1",
    "'two H2',      '## A\n## B\nBody',  2",
    "'code fence',  '```java\ncode```',  1",
  })
  void should_count_breakpoints(String label, String input, int expected) { ... }
  ```
- 测试分层：
  | 层 | 要求 | 依赖 |
  |---|---|---|
  | **纯算法单测** | 分块、RRF 计算、分数归一化 | 无外部依赖，内存数据 |
  | **DB 集成测试** | 索引、FTS5 搜索、向量写入 | SQLite 内存模式（`:memory:`） |
  | **LLM 集成测试** | 嵌入、重排、查询扩展 | 需要本地模型文件 |
  | **端到端测试** | 全管线串联 | 测试 fixture（10 个 markdown 文件） |
- 每个测试方法都要有 **断言消息**：`assertThat(score).as("RRF score for rank 1").isGreaterThan(0)`
- 搜索质量测试：准备 fixture 文档集 + 查询集，断言 top-3 命中期望文档

**④ 技术文档（`docs/<单元>.md`，每单元完成后写）**
- 每个单元的文档必须包含以下四部分：
  1. **实现了什么**：核心类/方法/算法概述，关键设计决策
  2. **对照 QMD 源码**：对应的 `.ts` 文件和函数，真实版比我多做了什么、为什么可以简化
  3. **AI 原理笔记**：这个环节的算法本质是什么，为什么这样设计
     - 例：为什么 chunk overlap 是 15%？为什么 RRF 的 k=60？为什么 rerank 用 chunk 不用 full body？
  4. **踩坑记录**：实现中遇到的问题和解决方案（SQLite 坑、Reactor 坑、模型加载坑）
- 文档内可贴关键代码片段（不超过 30 行），其余给文件路径引用
- 全部用中文撰写

## 交互偏好
- 全程汉语回答
- 先做后说：3 步以内的任务直接执行，不要先分析再确认
- 先看目录结构再读文件；读 QMD 源码只读相关函数
- 每做一个实现决策，说明"对应真实 QMD 哪里、我简化了什么、为什么可以简化"
- 每单元完成后：跑通全部测试 → 输出验收清单 → **停下等我确认再进下一单元**
- Reactor 链路用 `.checkpoint()` 标注步骤名，方便调试

## 模型文件
- 嵌入模型：`~/.cache/qmd/models/embeddinggemma-300M-Q8_0.gguf`（300M 参数，~320MB）
- 重排模型：`~/.cache/qmd/models/qwen3-reranker-0.6b-q8_0.gguf`（600M 参数，~640MB）
- 生成模型：`~/.cache/qmd/models/qmd-query-expansion-1.7B-q4_k_m.gguf`（1.7B 参数，~1GB）
- 模型已下载可直接使用，Java 端通过 llama.cpp 加载同一份 GGUF 文件

## 关键算法速查（实现时回查）

### 断点评分表
| 模式 | 分数 | 类型 |
|------|------|------|
| `\n#` (H1) | 100 | h1 |
| `\n##` (H2) | 90 | h2 |
| `\n###` (H3) | 80 | h3 |
| `` \n``` `` (代码围栏) | 80 | codeblock |
| `\n####` (H4) | 70 | h4 |
| `\n---` (HR) | 60 | hr |
| `\n\n+` (段落) | 20 | blank |
| `\n[-*]\s` (列表) | 5 | list |
| `\n` (换行) | 1 | newline |

### 分块参数
- CHUNK_SIZE_TOKENS = 900
- CHUNK_OVERLAP_TOKENS = 135（15%）
- CHUNK_WINDOW_TOKENS = 200
- avgCharsPerToken = 3（首次估算）→ 4（字符回退）

### RRF 公式
```
RRF_score(d) = Σ weight_i / (60 + rank_i)
  + 0.05 if rank == 1
  + 0.02 if rank in [2, 3]
```

### 位置感知混合权重
| 排名区间 | RRF 权重 | Rerank 权重 |
|---------|---------|------------|
| 1-3 | 0.75 | 0.25 |
| 4-10 | 0.60 | 0.40 |
| 11+ | 0.40 | 0.60 |

### 强信号绕过条件
同时满足以下三项 → 跳过查询扩展和重排：
- BM25 top-1 score ≥ 0.85
- top-1 与 top-2 分差 ≥ 0.15
- 无 intent 参数

### 嵌入批量策略
- 子批次大小：32 chunks
- 最大批次数：64 docs / 64MB
- 最大持续时间：30 分钟
- 失败降级：批量失败 → 逐条重试
- 重试逻辑：每 64 个成功 chunk 后重试失败项（最多 3 次）

### BM25 权重
- filepath: 1.5
- title: 4.0
- body: 1.0
- 归一化：`|bm25| / (1 + |bm25|)`

### 数据库 schema 要点
- WAL 模式
- busy_timeout = 120s
- FTS5 tokenize = 'porter unicode61'
- sqlite-vec distance_metric = cosine
- content 表 SHA-256 主键 → 内容寻址去重

## 项目记忆（随进展更新）

### 当前状态
尚未开始
