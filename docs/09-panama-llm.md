# Panama FFM 绑定 llama.cpp — 生产级实现

## 架构

```
Java (PanamaLlmSession)
    ↓ Panama FFM (Linker.downcallHandle)
libllama_shim.so (薄 C 垫片, ~50 行)
    ↓ 标准 C 调用
libllama.so → libggml-base.so → libggml-cpu.so
    ↓
GGUF 模型文件 (embeddinggemma-300M-Q8_0.gguf)
```

### 为什么需要 C 垫片？

llama.h 的核心 API 使用 struct-by-value 传参（`llama_model_params`、`llama_context_params`、`llama_batch`）。
在 Panama FFM 中，struct-by-value 需要精确的内存布局描述（`MemoryLayout.structLayout(...)`），
而 llama.cpp 版本更新时 struct 字段经常变化，导致绑定脆弱（segfault 或数据错位）。

垫片方案：C 侧 50 行代码把 struct 参数包装成指针/原始类型，Java 侧零 struct 布局代码。
版本升级只需重新编译垫片，Java 代码不变。

### 垫片导出函数（11 个）

| 函数 | 作用 | Java 绑定 |
|------|------|----------|
| `shim_backend_init()` | 全局初始化 | `MH_BACKEND_INIT` |
| `shim_backend_free()` | 全局清理 | `MH_BACKEND_FREE` |
| `shim_model_load(path, gpu_layers)` | 加载 GGUF | `MH_MODEL_LOAD` |
| `shim_model_free(model)` | 释放模型 | `MH_MODEL_FREE` |
| `shim_model_n_embd(model)` | 嵌入维度 | `MH_MODEL_N_EMBD` |
| `shim_model_has_encoder(model)` | 有编码器？ | `MH_MODEL_HAS_ENCODER` |
| `shim_ctx_create(model, n_ctx, threads, pooling, embed)` | 创建上下文 | `MH_CTX_CREATE` |
| `shim_ctx_free(ctx)` | 释放上下文 | `MH_CTX_FREE` |
| `shim_tokenize(model, text, len, out, max)` | 分词 | `MH_TOKENIZE` |
| `shim_embed(model, ctx, text, len, out, n_embd)` | 一站式嵌入 | `MH_EMBED` |
| `shim_kv_self_clear(ctx)` | 清空 KV cache | 预留 |

## Java 侧类

| 类 | 职责 |
|---|---|
| `LlamaNative` | 底层绑定：加载 .so + MethodHandle 声明 + 高层 API |
| `PanamaLlmSession` | LlmSession 实现：model + ctx 生命周期 + 嵌入 |
| `PanamaLlmSession.Factory` | 多会话共享模型的工厂 |

### LlamaNative 核心设计

```java
// 1. 加载共享库（顺序重要：ggml → llama → shim）
System.load(libDir + "/libggml-base.so");
System.load(libDir + "/libggml-cpu.so");
System.load(libDir + "/libllama.so");
System.load(libDir + "/libllama_shim.so");

// 2. 查找函数地址
SymbolLookup LOOKUP = SymbolLookup.loaderLookup().or(LINKER.defaultLookup());

// 3. 声明函数签名 → MethodHandle
MethodHandle MH_EMBED = LINKER.downcallHandle(
    LOOKUP.find("shim_embed").orElseThrow(),
    FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT)
);

// 4. 调用
int rc = (int) MH_EMBED.invokeExact(model, ctx, textPtr, textLen, outPtr, nEmbd);
```

### 内存管理

```java
try (var arena = Arena.ofConfined()) {
    // arena 内的分配自动释放
    var textPtr = arena.allocateFrom("你好世界");
    var outPtr = arena.allocate(JAVA_FLOAT, 768);

    // 调用 C 函数
    int rc = (int) MH_EMBED.invokeExact(model, ctx, textPtr, textLen, outPtr, nEmbd);

    // 读取结果
    float[] embedding = new float[768];
    MemorySegment.copy(outPtr, JAVA_FLOAT, 0, embedding, 0, 768);
}   // arena 关闭，textPtr 和 outPtr 自动释放
```

### 线程安全

- **model**（MemorySegment）：只读，可跨线程共享
- **ctx**（MemorySegment）：有状态（KV cache），嵌入操作加 `synchronized`
- 高并发场景：用 `Factory` 创建多个 session（各自独立 ctx）

## 编译步骤

```bash
# 1. 编译 llama.cpp 共享库
cd /home/magene/runtime/ai/llama.cpp
mkdir -p build && cd build
cmake .. -DBUILD_SHARED_LIBS=ON -DCMAKE_BUILD_TYPE=Release
cmake --build . -j$(nproc)

# 2. 编译 C 垫片
cd /home/magene/runtime/ai/llama.cpp
gcc -shared -fPIC -O2 \
  -I include -I ggml/include \
  -L build/bin -lllama -lggml-base -lggml-cpu \
  -Wl,-rpath,'$ORIGIN' \
  -o build/bin/libllama_shim.so \
  examples/llama_shim.c

# 3. 下载嵌入模型
mkdir -p ~/.cache/qmd/models
curl -L -o ~/.cache/qmd/models/embeddinggemma-300M-Q8_0.gguf \
  "https://huggingface.co/ggml-org/embeddinggemma-300M-GGUF/resolve/main/embeddinggemma-300M-Q8_0.gguf"

# 4. 运行测试
cd /home/magene/runtime/ai/mini-qmd
./gradlew test --tests "dev.mini.qmd.llm.panama.*" \
  -Djava.library.path=/home/magene/runtime/ai/llama.cpp/build/bin
```

## JVM 参数

```bash
# 运行时必需
--enable-native-access=ALL-UNNAMED
-Djava.library.path=/home/magene/runtime/ai/llama.cpp/build/bin
```

## 对照 QMD

| mini-qmd | QMD 位置 | 说明 |
|----------|---------|------|
| `LlamaNative` | 无（node-llama-cpp 内部） | QMD 用 node-llama-cpp npm 包，我们直接 Panama |
| `PanamaLlmSession` | `llm.ts:LlamaCpp` | 核心实现一致 |
| `shim_embed()` | `llm.ts:embed()` | C 侧一站式，减少跨语言调用次数 |
| `Factory` | `llm.ts:LLMSessionManager` | 多会话共享模型 |

### QMD 多做了什么
- GPU 自动探测（metal/vulkan/cuda → CPU fallback）
- Grammar 约束生成（查询扩展用 BNF grammar）
- Token 级截断（tokenize → 检查长度 → detokenize）
- 多 context 并行（N 个 context 并行推理 N 个 batch）
- 空闲定时器（5 分钟无操作自动释放 context）
