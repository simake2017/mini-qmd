/**
 * qmd/engine.h — mini-qmd 推理引擎公共 C API
 *
 * 设计原则：
 * - 纯 C 接口（extern "C"），FFI 友好（Java Panama / Python ctypes / Rust bindgen）
 * - 不透明句柄（opaque handle），隐藏 llama.cpp 实现细节
 * - 错误码返回（0 = 成功，负数 = 失败），不用异常
 * - 线程安全承诺：
 *   • qmd_model_t 只读，可跨线程共享
 *   • qmd_ctx_t 有状态（KV cache），每线程一个
 *
 * 用法示例：
 * @code
 *   qmd_engine_init();
 *   qmd_model_config_t cfg = qmd_model_default_config();
 *   qmd_model_t* model = qmd_model_load("embed.gguf", cfg);
 *   qmd_ctx_t* ctx = qmd_ctx_create(model);
 *
 *   float vec[768];
 *   qmd_embed(ctx, "hello world", vec, 768, false);
 *
 *   qmd_ctx_free(ctx);
 *   qmd_model_free(model);
 *   qmd_engine_shutdown();
 * @endcode
 *
 * @note 版本：0.1.0（阶段 0，最小可用）
 */
#pragma once

#include <stdint.h>
#include <stdbool.h>
#include <stddef.h>

#ifdef __cplusplus
extern "C" {
#endif

/* ─── 版本 ─────────────────────────────────────────── */

#define QMD_ENGINE_VERSION_MAJOR 0
#define QMD_ENGINE_VERSION_MINOR 1
#define QMD_ENGINE_VERSION_PATCH 0

/* ─── 错误码 ───────────────────────────────────────── */

#define QMD_OK                  0
#define QMD_ERR_GENERIC        -1
#define QMD_ERR_INVALID_ARG    -2
#define QMD_ERR_OOM            -3
#define QMD_ERR_MODEL_LOAD     -10
#define QMD_ERR_CTX_CREATE     -11
#define QMD_ERR_TOKENIZE       -20
#define QMD_ERR_ENCODE         -21
#define QMD_ERR_NO_EMBEDDING   -22
#define QMD_ERR_GENERATE       -30

/* ─── 不透明句柄 ─────────────────────────────────── */

/** 已加载的模型（只读，可跨线程共享） */
typedef struct qmd_model qmd_model_t;

/** 推理上下文（有状态，每线程一个） */
typedef struct qmd_ctx qmd_ctx_t;

/* ─── 配置结构 ───────────────────────────────────── */

/** 模型加载配置 */
typedef struct {
    int32_t  n_gpu_layers;    /**< GPU 层数（-1 = 全部，0 = 纯 CPU） */
    int32_t  n_threads;       /**< CPU 线程数（0 = 自动） */
    bool     use_mlock;       /**< 锁定内存防止换出 */
    bool     check_tensors;   /**< 校验 tensor 数据 */
} qmd_model_config_t;

/** 上下文配置 */
typedef struct {
    uint32_t n_ctx;           /**< 上下文长度（0 = 模型默认） */
    int32_t  n_threads;       /**< 线程数（0 = 继承模型配置） */
    int32_t  pooling_type;    /**< 池化类型（0=none, 1=mean, 2=cls, 3=last, 4=rank） */
    bool     embeddings;      /**< 是否输出嵌入向量 */
} qmd_ctx_config_t;

/** 池化类型常量（对应 llama_pooling_type） */
enum qmd_pooling_type {
    QMD_POOLING_NONE = 0,
    QMD_POOLING_MEAN = 1,
    QMD_POOLING_CLS  = 2,
    QMD_POOLING_LAST = 3,
    QMD_POOLING_RANK = 4,
};

/* ─── GPU 探测 ───────────────────────────────────── */

/** GPU 类型 */
typedef enum {
    QMD_GPU_NONE = 0,
    QMD_GPU_CUDA = 1,
    QMD_GPU_METAL = 2,
    QMD_GPU_VULKAN = 3,
    QMD_GPU_UNKNOWN = 99
} qmd_gpu_type_t;

/** GPU 信息 */
typedef struct {
    qmd_gpu_type_t type;          /**< GPU 类型 */
    char name[256];               /**< GPU 名称 */
    size_t vram_total_mb;         /**< 总 VRAM (MB) */
    size_t vram_free_mb;          /**< 可用 VRAM (MB) */
    int32_t recommended_layers;   /**< 推荐的 GPU 层数 */
} qmd_gpu_info_t;

/**
 * 探测可用的 GPU。
 *
 * @param out_info 输出 GPU 信息
 * @return QMD_OK 或错误码
 */
int qmd_detect_gpu(qmd_gpu_info_t* out_info);

/* ─── 全局初始化/清理 ──────────────────────────── */

/** 初始化引擎（进程启动时调用一次） */
int qmd_engine_init(void);

/** 关闭引擎（进程退出前调用） */
void qmd_engine_shutdown(void);

/** 获取版本字符串 */
const char* qmd_engine_version(void);

/* ─── 默认配置 ─────────────────────────────────── */

/** 默认模型配置（n_gpu_layers=0, n_threads=0, 纯 CPU） */
qmd_model_config_t qmd_model_default_config(void);

/** 默认上下文配置 */
qmd_ctx_config_t qmd_ctx_default_config(void);

/* ─── 模型生命周期 ─────────────────────────────── */

/**
 * 加载 GGUF 模型。
 *
 * @param path GGUF 文件路径（UTF-8）
 * @param cfg  加载配置
 * @return 模型句柄；失败返回 NULL（用 qmd_last_error() 获取详情）
 */
qmd_model_t* qmd_model_load(const char* path, qmd_model_config_t cfg);

/** 释放模型 */
void qmd_model_free(qmd_model_t* model);

/** 获取嵌入向量维度（如 768） */
int32_t qmd_model_n_embd(const qmd_model_t* model);

/** 模型是否有 encoder（嵌入模型通常是 encoder-only） */
bool qmd_model_has_encoder(const qmd_model_t* model);

/** 获取训练时的上下文长度 */
int32_t qmd_model_n_ctx_train(const qmd_model_t* model);

/* ─── 上下文生命周期 ──────────────────────────── */

/**
 * 创建推理上下文。
 * @param model 已加载的模型
 * @param cfg   上下文配置
 * @return 上下文句柄；失败返回 NULL
 */
qmd_ctx_t* qmd_ctx_create(qmd_model_t* model, qmd_ctx_config_t cfg);

/** 释放上下文 */
void qmd_ctx_free(qmd_ctx_t* ctx);

/* ─── 嵌入 ────────────────────────────────────── */

/**
 * 嵌入单段文本。
 *
 * @param ctx           推理上下文
 * @param text          UTF-8 文本
 * @param out_embedding 输出 float buffer（调用者分配，size >= n_embd）
 * @param n_embd        buffer 容量（必须 == 模型维度）
 * @param is_query      true = 查询（加 task prefix），false = 文档
 * @return QMD_OK 或错误码
 */
int qmd_embed(
    qmd_ctx_t*  ctx,
    const char* text,
    float*      out_embedding,
    int32_t     n_embd,
    bool        is_query);

/**
 * 批量嵌入（多 context 并行）。
 * <p>
 * 使用多个 context 并行嵌入多个文本，提升吞吐量。
 * 线程安全：每个 context 独立使用。
 *
 * @param model          嵌入模型
 * @param contexts       context 数组（调用者分配）
 * @param n_contexts     context 数量
 * @param texts          文本数组
 * @param n_texts        文本数量
 * @param out_embeddings 输出 float buffer（size >= n_texts * n_embd）
 * @param n_embd         每个嵌入的维度
 * @param is_query       true = 查询，false = 文档
 * @return QMD_OK 或错误码
 */
int qmd_embed_batch(
    qmd_model_t*  model,
    qmd_ctx_t**   contexts,
    int32_t       n_contexts,
    const char**  texts,
    int32_t       n_texts,
    float*        out_embeddings,
    int32_t       n_embd,
    bool          is_query);

/* ─── 重排（Cross-Encoder） ──────────────────── */

/**
 * 对 query-document 对打分。
 *
 * @param ctx       推理上下文（embeddings=false）
 * @param query     查询文本
 * @param doc       文档文本
 * @param out_score 输出相关性分数 [0, 1]
 * @return QMD_OK 或错误码
 */
int qmd_rerank(
    qmd_ctx_t*  ctx,
    const char* query,
    const char* doc,
    float*      out_score);

/* ─── 文本生成（Grammar 约束） ───────────────── */

/**
 * 文本生成。
 *
 * @param ctx          推理上下文
 * @param prompt       提示文本
 * @param grammar_bnf  BNF grammar（NULL = 无约束）
 * @param out_text     输出 buffer
 * @param out_max      buffer 容量
 * @param max_tokens   最大生成 token 数
 * @param temperature  采样温度（0 = greedy）
 * @param top_p        nucleus sampling
 * @return 生成的字节数；负数 = 错误码
 */
int qmd_generate(
    qmd_ctx_t*  ctx,
    const char* prompt,
    const char* grammar_bnf,
    char*       out_text,
    int32_t     out_max,
    int32_t     max_tokens,
    float       temperature,
    float       top_p);

/* ─── Token 操作 ─────────────────────────────── */

/**
 * 计算文本 token 数（不分词，只计数）。
 * @return token 数；负数 = 错误码
 */
int qmd_token_count(qmd_model_t* model, const char* text);

/* ─── 错误处理 ────────────────────────────────── */

/**
 * 获取最近一次错误的详情（线程本地）。
 * @return 错误描述字符串（静态存储，不要 free）
 */
const char* qmd_last_error(void);

#ifdef __cplusplus
}
#endif
