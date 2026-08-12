# 阶段 0 完成报告：C++ 引擎 + Java IPC 链路

## 完成清单

### C++ 层（cpp/）

| 文件 | 内容 | 行数 |
|------|------|------|
| `CMakeLists.txt` | 顶层构建，llama.cpp subdirectory | 40 |
| `engine/include/qmd/engine.h` | 公共 C API（FFI 友好） | 160 |
| `engine/src/engine.cpp` | 引擎核心实现 | 270 |
| `engine/CMakeLists.txt` | qmd-engine 静态库 | 25 |
| `cli/src/main.cpp` | qmd-cli 命令行工具 | 90 |
| `cli/CMakeLists.txt` | CLI 构建 | 12 |
| `server/src/main.cpp` | IPC daemon 占位 | 10 |
| `server/CMakeLists.txt` | Server 构建 | 12 |

### Java 层（java/）

| 文件 | 内容 |
|------|------|
| `settings.gradle.kts` | 多模块项目配置 |
| `build.gradle.kts` | 全局依赖（JUnit、AssertJ、SLF4J） |
| `qmd-llm/LlmSession.java` | LLM 会话接口 |
| `qmd-llm/IpcLlmSession.java` | IPC 实现（子进程调用 C++） |
| `qmd-llm/IpcLlmSessionTest.java` | 3 个集成测试 |

## 接口契约（engine.h）

```c
// 全局初始化
int qmd_engine_init(void);
void qmd_engine_shutdown(void);

// 模型生命周期
qmd_model_t* qmd_model_load(const char* path, qmd_model_config_t cfg);
void qmd_model_free(qmd_model_t* model);
int32_t qmd_model_n_embd(const qmd_model_t* model);

// 上下文生命周期
qmd_ctx_t* qmd_ctx_create(qmd_model_t* model, qmd_ctx_config_t cfg);
void qmd_ctx_free(qmd_ctx_t* ctx);

// 嵌入（线程安全）
int qmd_embed(qmd_ctx_t* ctx, const char* text, float* out, int32_t n_embd, bool is_query);

// Token 计数
int qmd_token_count(qmd_model_t* model, const char* text);

// 阶段 0 不实现（返回错误）
int qmd_rerank(...);
int qmd_generate(...);
```

## 验证结果

### C++ CLI 直接验证
```bash
$ ./qmd-cli embed ~/.cache/qmd/models/embeddinggemma-300M-Q8_0.gguf "Hello world"
-0.20216969
0.03495275
... (768 行)
$ # 验证 L2 norm
$ ./qmd-cli embed ... | python3 -c "import sys,math; v=[float(x) for x in sys.stdin]; print(math.sqrt(sum(x*x for x in v)))"
1.000000
```

### Java → C++ IPC 验证
```
should_embed_english_text()        PASSED  0.697s
should_produce_deterministic_results() PASSED  1.529s
should_handle_chinese_text()       PASSED  0.685s
```

## 架构验证

```
Java (IpcLlmSession)
  ↓ ProcessBuilder + stdio
  ↓ 每行一个 float，共 768 行
C++ (qmd-cli embed)
  ↓ 链接 libqmd-engine.a
  ↓ 调用 qmd_embed()
llama.cpp (libllama.a)
  ↓ llama_tokenize → llama_encode → llama_get_embeddings_seq
GGUF (embeddinggemma-300M-Q8_0.gguf)
```

## 设计决策记录

### 为什么用 fmt 而不是 std::format？
Debian clang 18 + libstdc++ 10 不支持 C++20 `<format>`。fmt 是成熟替代方案。

### 为什么 qmd_model_t 是不透明句柄？
隐藏 llama.cpp 实现细节，FFI 友好（Java/Panama、Python/ctypes 都可直接使用指针）。

### 为什么 IPC 用 stdout 而不是 JSON-RPC？
阶段 0 最简单实现。每行一个 float 便于解析。阶段 1 改为 JSON-RPC daemon。

### 为什么每次调用启动新进程？
阶段 0 简化实现（~100ms 进程启动 + ~600ms 模型加载）。阶段 1 改为长驻 daemon。

## 阶段 1 计划

1. **C++ 补全**
   - 实现 `qmd_rerank()`（Qwen3-Reranker 模型）
   - 实现 `qmd_generate()`（grammar 约束生成）
   - `qmd_tokenize_truncated()`（token 级截断）

2. **C++ IPC daemon**
   - `qmd-engine-server`：JSON-RPC over stdio
   - 模型常驻内存（避免每次加载）
   - 多模型池（embed + rerank + generate）

3. **Java 侧**
   - `DaemonIpcLlmSession`：连接长驻 daemon
   - Spring Boot WebFlux 骨架
   - REST API + MCP HTTP Server

## 项目统计

| 指标 | 数值 |
|------|------|
| C++ 源文件 | 6 个 |
| C++ 代码行数 | ~620 行 |
| Java 源文件 | 3 个（llm 模块） |
| Java 代码行数 | ~200 行 |
| IPC 集成测试 | 3 个全绿 |
| 构建时间 | C++ ~3min（首次），Java ~8s |
| 运行时模型 | embeddinggemma-300M-Q8_0.gguf (334MB) |
