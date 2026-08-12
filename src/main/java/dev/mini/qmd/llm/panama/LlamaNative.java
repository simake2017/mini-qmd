package dev.mini.qmd.llm.panama;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;

import static java.lang.foreign.ValueLayout.*;

/**
 * llama.cpp Panama FFM 绑定 — 通过薄 C 垫片（libllama_shim.so）调用。
 * <p>
 * 为什么用垫片而不是直接绑 llama.h：
 * <ul>
 *   <li>llama.h 的 struct-by-value（model_params/context_params/batch）需要精确内存布局，
 *       版本一变就 segfault。垫片把这些全部包装成指针传递</li>
 *   <li>垫片只暴露 11 个函数，全是 primitive + pointer，Java 侧零 struct 布局代码</li>
 *   <li>垫片编译在 llama.cpp 同目录，与 libllama.so 版本严格匹配</li>
 * </ul>
 * <p>
 * 调用链：Java → libllama_shim.so → libllama.so → libggml-*.so
 *
 * @see PanamaLlmSession 上层会话封装
 */
public final class LlamaNative {

    private static final Logger log = LoggerFactory.getLogger(LlamaNative.class);
    private static final Linker LINKER = Linker.nativeLinker();
    private static final SymbolLookup LOOKUP;
    private static volatile boolean initialized = false;

    /** Pooling 类型常量 — 嵌入模型通常用 MEAN 或 CLS */
    public static final int POOLING_NONE = 0;
    public static final int POOLING_MEAN = 1;
    public static final int POOLING_CLS  = 2;
    public static final int POOLING_LAST = 3;
    public static final int POOLING_RANK = 4;

    // ─── 静态初始化：加载共享库 + 绑定函数 ──────────────

    static {
        // 只需加载 shim，动态链接器自动解析 libllama + libggml 依赖
        // （shim 编译时用 --no-as-needed + -rpath 记录了绝对路径）
        String libDir = System.getProperty("llama.lib.path",
                "/home/magene/runtime/ai/llama.cpp/build/bin");

        loadLib(libDir, "llama_shim");

        LOOKUP = SymbolLookup.loaderLookup().or(LINKER.defaultLookup());
    }

    private static void loadLib(String dir, String name) {
        String path = dir + "/" + System.mapLibraryName(name);
        try {
            System.load(path);
            log.debug("已加载: {}", path);
        } catch (UnsatisfiedLinkError e) {
            throw new RuntimeException("无法加载 " + path + "。请编译 llama.cpp: "
                    + "cd llama.cpp && mkdir build && cd build && cmake .. -DBUILD_SHARED_LIBS=ON && cmake --build . -j$(nproc)",
                    e);
        }
    }

    // ─── 方法句柄（全部通过 shim，零 struct 布局） ────

    // void shim_backend_init(void)
    private static final MethodHandle MH_BACKEND_INIT = downcall("shim_backend_init",
            FunctionDescriptor.ofVoid());

    // void shim_backend_free(void)
    private static final MethodHandle MH_BACKEND_FREE = downcall("shim_backend_free",
            FunctionDescriptor.ofVoid());

    // struct llama_model * shim_model_load(const char * path, int32_t n_gpu_layers)
    private static final MethodHandle MH_MODEL_LOAD = downcall("shim_model_load",
            FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_INT));

    // void shim_model_free(struct llama_model * model)
    private static final MethodHandle MH_MODEL_FREE = downcall("shim_model_free",
            FunctionDescriptor.ofVoid(ADDRESS));

    // int32_t shim_model_n_embd(const struct llama_model * model)
    private static final MethodHandle MH_MODEL_N_EMBD = downcall("shim_model_n_embd",
            FunctionDescriptor.of(JAVA_INT, ADDRESS));

    // bool shim_model_has_encoder(const struct llama_model * model)
    private static final MethodHandle MH_MODEL_HAS_ENCODER = downcall("shim_model_has_encoder",
            FunctionDescriptor.of(JAVA_BOOLEAN, ADDRESS));

    // struct llama_context * shim_ctx_create(model, n_ctx, n_threads, pooling_type, embeddings)
    private static final MethodHandle MH_CTX_CREATE = downcall("shim_ctx_create",
            FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_BOOLEAN));

    // void shim_ctx_free(struct llama_context * ctx)
    private static final MethodHandle MH_CTX_FREE = downcall("shim_ctx_free",
            FunctionDescriptor.ofVoid(ADDRESS));

    // int32_t shim_tokenize(model, text, text_len, tokens_out, max_tokens)
    private static final MethodHandle MH_TOKENIZE = downcall("shim_tokenize",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT));

    // int32_t shim_embed(model, ctx, text, text_len, out_embedding, n_embd)
    private static final MethodHandle MH_EMBED = downcall("shim_embed",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT));

    // int32_t shim_rerank(model, ctx, query, query_len, doc, doc_len, out_score)
    private static final MethodHandle MH_RERANK = downcall("shim_rerank",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT, ADDRESS));

    // int32_t shim_generate(model, ctx, prompt, prompt_len, grammar, out_text, out_max, max_tokens, temp, top_p)
    private static final MethodHandle MH_GENERATE = downcall("shim_generate",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, JAVA_INT, ADDRESS,
                    ADDRESS, JAVA_INT, JAVA_INT, JAVA_FLOAT, JAVA_FLOAT));

    // int32_t shim_tokenize_truncated(model, text, text_len, tokens_out, max_tokens)
    private static final MethodHandle MH_TOKENIZE_TRUNC = downcall("shim_tokenize_truncated",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT));

    // int32_t shim_detokenize(model, tokens, n_tokens, text_out, text_out_max)
    private static final MethodHandle MH_DETOKENIZE = downcall("shim_detokenize",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT));

    // int32_t shim_token_count(model, text, text_len)
    private static final MethodHandle MH_TOKEN_COUNT = downcall("shim_token_count",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT));

    // int32_t shim_model_n_ctx_train(model)
    private static final MethodHandle MH_MODEL_N_CTX_TRAIN = downcall("shim_model_n_ctx_train",
            FunctionDescriptor.of(JAVA_INT, ADDRESS));

    // ─── 高层 API ─────────────────────────────────────

    /**
     * 加载 GGUF 模型。
     *
     * @param modelPath  GGUF 文件路径
     * @param nGpuLayers GPU 层数（-1=全部, 0=纯CPU）
     * @return 模型指针（MemorySegment），用于后续操作
     * @throws LlamaException 加载失败
     */
    public static MemorySegment loadModel(String modelPath, int nGpuLayers) {
        try (var arena = Arena.ofConfined()) {
            var pathPtr = arena.allocateFrom(modelPath);
            var model = (MemorySegment) MH_MODEL_LOAD.invokeExact(pathPtr, nGpuLayers);
            if (model.equals(MemorySegment.NULL)) {
                throw new LlamaException("模型加载失败: " + modelPath);
            }
            log.info("模型加载成功: {} (gpu_layers={})", modelPath, nGpuLayers);
            // 模型指针跨 arena 存活，返回 reinterpret 到全局 scope
            return model.reinterpret(Long.MAX_VALUE);
        } catch (LlamaException e) {
            throw e;
        } catch (Throwable e) {
            throw new LlamaException("shim_model_load 调用失败", e);
        }
    }

    /**
     * 释放模型。
     */
    public static void freeModel(MemorySegment model) {
        try {
            MH_MODEL_FREE.invokeExact(model);
            log.info("模型已释放");
        } catch (Throwable e) {
            log.warn("释放模型失败: {}", e.getMessage());
        }
    }

    /**
     * 获取模型的嵌入向量维度。
     */
    public static int getEmbeddingDimension(MemorySegment model) {
        try {
            return (int) MH_MODEL_N_EMBD.invokeExact(model);
        } catch (Throwable e) {
            throw new LlamaException("获取 n_embd 失败", e);
        }
    }

    /**
     * 模型是否有 encoder（嵌入模型通常是 encoder-only）。
     */
    public static boolean hasEncoder(MemorySegment model) {
        try {
            return (boolean) MH_MODEL_HAS_ENCODER.invokeExact(model);
        } catch (Throwable e) {
            return false;
        }
    }

    /**
     * 创建推理上下文。
     *
     * @param model      已加载的模型
     * @param nCtx       上下文长度（0=默认 2048）
     * @param nThreads   CPU 线程数（0=自动）
     * @param poolingType 池化类型（POOLING_MEAN/CLS/LAST）
     * @param embeddings  是否输出嵌入向量
     * @return 上下文指针
     */
    public static MemorySegment createContext(MemorySegment model, int nCtx,
                                               int nThreads, int poolingType, boolean embeddings) {
        try {
            var ctx = (MemorySegment) MH_CTX_CREATE.invokeExact(
                    model, nCtx, nThreads, poolingType, embeddings);
            if (ctx.equals(MemorySegment.NULL)) {
                throw new LlamaException("上下文创建失败");
            }
            log.debug("上下文创建成功: n_ctx={}, threads={}, pooling={}", nCtx, nThreads, poolingType);
            return ctx.reinterpret(Long.MAX_VALUE);
        } catch (LlamaException e) {
            throw e;
        } catch (Throwable e) {
            throw new LlamaException("shim_ctx_create 调用失败", e);
        }
    }

    /**
     * 释放上下文。
     */
    public static void freeContext(MemorySegment ctx) {
        try {
            MH_CTX_FREE.invokeExact(ctx);
            log.debug("上下文已释放");
        } catch (Throwable e) {
            log.warn("释放上下文失败: {}", e.getMessage());
        }
    }

    /**
     * 嵌入单段文本 — 一站式调用（tokenize + encode + get_embeddings）。
     * <p>
     * 线程安全：每次调用使用独立的 arena，但共享同一个 ctx，
     * 因此并发嵌入需要外部同步（PanamaLlmSession 用 synchronized 保证）。
     *
     * @param model 模型指针
     * @param ctx   上下文指针
     * @param text  输入文本
     * @param nEmbd 向量维度（从 getEmbeddingDimension 获取）
     * @return 嵌入向量（float 数组，已 L2 归一化）
     */
    public static float[] embed(MemorySegment model, MemorySegment ctx, String text, int nEmbd) {
        try (var arena = Arena.ofConfined()) {
            byte[] textBytes = text.getBytes(StandardCharsets.UTF_8);
            var textPtr = arena.allocate(textBytes.length + 1);
            textPtr.copyFrom(MemorySegment.ofArray(textBytes));
            textPtr.set(JAVA_BYTE, textBytes.length, (byte) 0); // null terminator

            var outPtr = arena.allocate(JAVA_FLOAT, nEmbd);

            int rc = (int) MH_EMBED.invokeExact(
                    model, ctx, textPtr, textBytes.length, outPtr, nEmbd);

            if (rc != 0) {
                throw new LlamaException("嵌入失败 (rc=" + rc + "), text='"
                        + text.substring(0, Math.min(50, text.length())) + "...'");
            }

            // 读取结果
            float[] embedding = new float[nEmbd];
            MemorySegment.copy(outPtr, JAVA_FLOAT, 0, embedding, 0, nEmbd);

            // L2 归一化 → 单位向量（cosine distance 需要）
            l2Normalize(embedding);

            return embedding;
        } catch (LlamaException e) {
            throw e;
        } catch (Throwable e) {
            throw new LlamaException("shim_embed 调用失败", e);
        }
    }

    /**
     * L2 归一化 — 将向量缩放到单位长度。
     * 嵌入模型输出未归一化向量，cosine distance 需要单位向量。
     */
    public static void l2Normalize(float[] vec) {
        float norm = 0;
        for (float v : vec) norm += v * v;
        norm = (float) Math.sqrt(norm);
        if (norm > 1e-8f) {
            for (int i = 0; i < vec.length; i++) vec[i] /= norm;
        }
    }

    // ─── 高层 API：重排 ───────────────────────────────

    /**
     * 重排：对 query-document 对打相关性分。
     *
     * @param model reranker 模型
     * @param ctx   上下文（embeddings=false）
     * @param query 查询文本
     * @param doc   文档文本
     * @return 相关性分数 [0, 1]
     */
    public static float rerank(MemorySegment model, MemorySegment ctx, String query, String doc) {
        try (var arena = Arena.ofConfined()) {
            var queryBytes = query.getBytes(StandardCharsets.UTF_8);
            var docBytes = doc.getBytes(StandardCharsets.UTF_8);
            var queryPtr = arena.allocate(queryBytes.length + 1);
            queryPtr.copyFrom(MemorySegment.ofArray(queryBytes));
            queryPtr.set(JAVA_BYTE, queryBytes.length, (byte) 0);
            var docPtr = arena.allocate(docBytes.length + 1);
            docPtr.copyFrom(MemorySegment.ofArray(docBytes));
            docPtr.set(JAVA_BYTE, docBytes.length, (byte) 0);
            var scorePtr = arena.allocate(JAVA_FLOAT, 1);

            int rc = (int) MH_RERANK.invokeExact(model, ctx,
                    queryPtr, queryBytes.length, docPtr, docBytes.length, scorePtr);
            if (rc != 0) {
                throw new LlamaException("rerank 失败 (rc=" + rc + ")");
            }
            return scorePtr.get(JAVA_FLOAT, 0);
        } catch (LlamaException e) {
            throw e;
        } catch (Throwable e) {
            throw new LlamaException("shim_rerank 调用失败", e);
        }
    }

    // ─── 高层 API：文本生成 ───────────────────────────

    /**
     * Grammar 约束文本生成。
     *
     * @param model      生成模型
     * @param ctx        上下文
     * @param prompt     提示文本
     * @param grammarBnf BNF grammar（null = 无约束）
     * @param maxTokens  最大生成 token 数
     * @param temperature 采样温度（0 = greedy）
     * @param topP       nucleus sampling
     * @return 生成的文本
     */
    public static String generate(MemorySegment model, MemorySegment ctx,
                                   String prompt, String grammarBnf,
                                   int maxTokens, float temperature, float topP) {
        try (var arena = Arena.ofConfined()) {
            var promptBytes = prompt.getBytes(StandardCharsets.UTF_8);
            var promptPtr = arena.allocate(promptBytes.length + 1);
            promptPtr.copyFrom(MemorySegment.ofArray(promptBytes));
            promptPtr.set(JAVA_BYTE, promptBytes.length, (byte) 0);

            MemorySegment grammarPtr = (grammarBnf != null && !grammarBnf.isEmpty())
                    ? arena.allocateFrom(grammarBnf) : MemorySegment.NULL;

            int outMax = maxTokens * 8; // 每 token 最多 8 字节
            var outPtr = arena.allocate(outMax);

            int len = (int) MH_GENERATE.invokeExact(model, ctx,
                    promptPtr, promptBytes.length, grammarPtr,
                    outPtr, outMax, maxTokens, temperature, topP);

            if (len < 0) {
                throw new LlamaException("generate 失败 (rc=" + len + ")");
            }

            byte[] outBytes = new byte[len];
            MemorySegment.copy(outPtr, JAVA_BYTE, 0, outBytes, 0, len);
            return new String(outBytes, StandardCharsets.UTF_8);
        } catch (LlamaException e) {
            throw e;
        } catch (Throwable e) {
            throw new LlamaException("shim_generate 调用失败", e);
        }
    }

    // ─── 高层 API：Token 操作 ─────────────────────────

    /**
     * 计算文本的 token 数（不分词，只计数）。
     */
    public static int tokenCount(MemorySegment model, String text) {
        try (var arena = Arena.ofConfined()) {
            var textBytes = text.getBytes(StandardCharsets.UTF_8);
            var textPtr = arena.allocate(textBytes.length + 1);
            textPtr.copyFrom(MemorySegment.ofArray(textBytes));
            textPtr.set(JAVA_BYTE, textBytes.length, (byte) 0);

            int count = (int) MH_TOKEN_COUNT.invokeExact(model, textPtr, textBytes.length);
            return count < 0 ? -count : count;
        } catch (Throwable e) {
            throw new LlamaException("token_count 失败", e);
        }
    }

    /**
     * 分词并截断到 maxTokens，返回截断后的文本。
     * <p>
     * 用于嵌入前的 token 级截断：tokenize → truncate → detokenize。
     *
     * @see <a href="qmd:src/llm.ts">QMD token truncation</a>
     */
    public static String tokenizeAndTruncate(MemorySegment model, String text, int maxTokens) {
        try (var arena = Arena.ofConfined()) {
            var textBytes = text.getBytes(StandardCharsets.UTF_8);
            var textPtr = arena.allocate(textBytes.length + 1);
            textPtr.copyFrom(MemorySegment.ofArray(textBytes));
            textPtr.set(JAVA_BYTE, textBytes.length, (byte) 0);

            var tokensPtr = arena.allocate(JAVA_INT, maxTokens);
            int nTokens = (int) MH_TOKENIZE_TRUNC.invokeExact(
                    model, textPtr, textBytes.length, tokensPtr, maxTokens);
            if (nTokens <= 0) return text;

            // detokenize 回文本
            int outMax = nTokens * 8;
            var outPtr = arena.allocate(outMax);
            int len = (int) MH_DETOKENIZE.invokeExact(model, tokensPtr, nTokens, outPtr, outMax);
            if (len <= 0) return text;

            byte[] outBytes = new byte[len];
            MemorySegment.copy(outPtr, JAVA_BYTE, 0, outBytes, 0, len);
            return new String(outBytes, StandardCharsets.UTF_8);
        } catch (Throwable e) {
            log.warn("tokenize_and_truncate 失败，返回原文: {}", e.getMessage());
            return text;
        }
    }

    /**
     * 获取模型的训练上下文长度。
     */
    public static int getTrainContextSize(MemorySegment model) {
        try {
            return (int) MH_MODEL_N_CTX_TRAIN.invokeExact(model);
        } catch (Throwable e) {
            return 2048; // fallback
        }
    }

    /**
     * 确保 llama.cpp 后端已初始化。首次调用时执行 backend_init。
     */
    public static synchronized void ensureInitialized() {
        if (!initialized) {
            try {
                MH_BACKEND_INIT.invokeExact();
                initialized = true;
                log.info("llama.cpp 后端初始化完成（Panama FFM）");
            } catch (Throwable e) {
                throw new LlamaException("shim_backend_init 失败", e);
            }
        }
    }

    /**
     * 全局清理（JVM shutdown 时调用）。
     */
    public static void shutdown() {
        try {
            MH_BACKEND_FREE.invokeExact();
            log.info("llama.cpp 后端已清理");
        } catch (Throwable e) {
            log.warn("后端清理失败: {}", e.getMessage());
        }
    }

    // ─── 内部方法 ──────────────────────────────────────

    private static MethodHandle downcall(String name, FunctionDescriptor desc) {
        var addr = LOOKUP.find(name).orElseThrow(() ->
                new UnsatisfiedLinkError("未找到 shim 函数: " + name));
        return LINKER.downcallHandle(addr, desc);
    }

    private LlamaNative() {}

    // ─── 异常 ──────────────────────────────────────────

    public static class LlamaException extends RuntimeException {
        public LlamaException(String message) { super(message); }
        public LlamaException(String message, Throwable cause) { super(message, cause); }
    }
}
