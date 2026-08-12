/**
 * engine.cpp — mini-qmd 推理引擎核心实现
 *
 * 阶段 0 实现范围：
 * - 全局初始化/清理
 * - 模型加载/释放
 * - 上下文创建/释放
 * - 嵌入（embed）
 * - Token 计数
 *
 * 后续阶段补全：
 * - 重排（rerank）
 * - 生成（generate）+ grammar
 *
 * 注：Debian clang 18 + libstdc++ 10 不支持 <format>，使用 fmt 库替代
 */
#include "qmd/engine.h"

#include "llama.h"
#include "ggml-backend.h"

#include <thread>
#include <vector>

#include <fmt/format.h>

#include <cmath>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <string_view>
#include <vector>

// ─── 内部数据结构 ─────────────────────────────────────

/** 模型包装 — 持有 llama_model + 元信息 */
struct qmd_model {
    llama_model*              llama;
    const llama_vocab*        vocab;
    int32_t                   n_embd;
    int32_t                   n_ctx_train;
    bool                      has_encoder;
    std::string               path;       // 用于诊断
};

/** 上下文包装 — 持有 llama_context + 临时 buffer */
struct qmd_ctx {
    qmd_model*                model;      // 不拥有，只引用
    llama_context*            llama;
    std::vector<llama_token>  token_buf;  // 复用避免频繁 malloc
};

// ─── 线程本地错误信息 ─────────────────────────────────

static thread_local std::string g_last_error;

static void set_error(std::string msg) {
    g_last_error = std::move(msg);
}

// ─── 全局状态 ─────────────────────────────────────────

static std::once_flag g_init_flag;
static bool g_initialized = false;

// ─── 版本 ─────────────────────────────────────────────

static std::string make_version_string() {
    return fmt::format("{}.{}.{}",
        QMD_ENGINE_VERSION_MAJOR,
        QMD_ENGINE_VERSION_MINOR,
        QMD_ENGINE_VERSION_PATCH);
}

static const std::string g_version = make_version_string();

// ─── GPU 探测 ─────────────────────────────────────

int qmd_detect_gpu(qmd_gpu_info_t* out_info) {
    if (!out_info) return QMD_ERR_INVALID_ARG;

    // 初始化默认值
    std::memset(out_info, 0, sizeof(qmd_gpu_info_t));
    out_info->type = QMD_GPU_NONE;
    std::strncpy(out_info->name, "CPU", sizeof(out_info->name) - 1);

    // 枚举所有 backend registries
    size_t reg_count = ggml_backend_reg_count();
    for (size_t i = 0; i < reg_count; ++i) {
        ggml_backend_reg_t reg = ggml_backend_reg_get(i);
        size_t dev_count = ggml_backend_reg_dev_count(reg);

        for (size_t j = 0; j < dev_count; ++j) {
            ggml_backend_dev_t dev = ggml_backend_reg_dev_get(reg, j);
            enum ggml_backend_dev_type dev_type = ggml_backend_dev_type(dev);

            // 只关心 GPU 设备
            if (dev_type == GGML_BACKEND_DEVICE_TYPE_GPU ||
                dev_type == GGML_BACKEND_DEVICE_TYPE_IGPU) {

                // 获取设备名称
                const char* name = ggml_backend_dev_name(dev);
                if (name) {
                    std::strncpy(out_info->name, name, sizeof(out_info->name) - 1);
                }

                // 获取 VRAM 信息
                size_t free_mem = 0, total_mem = 0;
                ggml_backend_dev_memory(dev, &free_mem, &total_mem);
                out_info->vram_total_mb = total_mem / (1024 * 1024);
                out_info->vram_free_mb = free_mem / (1024 * 1024);

                // 判断 GPU 类型（通过名称）
                std::string name_lower = name ? name : "";
                std::transform(name_lower.begin(), name_lower.end(), name_lower.begin(), ::tolower);

                if (name_lower.find("cuda") != std::string::npos ||
                    name_lower.find("nvidia") != std::string::npos) {
                    out_info->type = QMD_GPU_CUDA;
                } else if (name_lower.find("metal") != std::string::npos ||
                           name_lower.find("apple") != std::string::npos) {
                    out_info->type = QMD_GPU_METAL;
                } else if (name_lower.find("vulkan") != std::string::npos) {
                    out_info->type = QMD_GPU_VULKAN;
                } else {
                    out_info->type = QMD_GPU_UNKNOWN;
                }

                // 推荐 GPU 层数（基于 VRAM）
                // 经验公式：每层约 50MB（embeddinggemma-300M）
                if (out_info->vram_free_mb > 0) {
                    int32_t layers = static_cast<int32_t>(out_info->vram_free_mb / 50);
                    out_info->recommended_layers = std::max(0, std::min(layers, 100));
                }

                // 找到第一个 GPU 就返回
                return QMD_OK;
            }
        }
    }

    // 未找到 GPU
    return QMD_OK;
}

// ─── 全局初始化/清理 ──────────────────────────────────

int qmd_engine_init(void) {
    std::call_once(g_init_flag, []() {
        llama_backend_init();
        g_initialized = true;
    });
    return QMD_OK;
}

void qmd_engine_shutdown(void) {
    if (g_initialized) {
        llama_backend_free();
        g_initialized = false;
    }
}

const char* qmd_engine_version(void) {
    return g_version.c_str();
}

// ─── 默认配置 ─────────────────────────────────────────

qmd_model_config_t qmd_model_default_config(void) {
    return qmd_model_config_t{
        .n_gpu_layers  = 0,       // 纯 CPU
        .n_threads     = 0,       // 自动
        .use_mlock     = false,
        .check_tensors = false,
    };
}

qmd_ctx_config_t qmd_ctx_default_config(void) {
    return qmd_ctx_config_t{
        .n_ctx        = 0,                          // 模型默认
        .n_threads    = 0,                          // 继承模型
        .pooling_type = QMD_POOLING_MEAN,           // 嵌入模型推荐
        .embeddings   = true,
    };
}

// ─── 模型生命周期 ─────────────────────────────────────

qmd_model_t* qmd_model_load(const char* path, qmd_model_config_t cfg) {
    if (!g_initialized) {
        set_error("engine not initialized, call qmd_engine_init() first");
        return nullptr;
    }
    if (!path) {
        set_error("path is null");
        return nullptr;
    }

    // 构造 llama.cpp 模型参数
    auto params = llama_model_default_params();
    params.n_gpu_layers  = cfg.n_gpu_layers;
    params.check_tensors = cfg.check_tensors;
    // use_mlock 在新版 llama.cpp 中已移除

    auto* llama = llama_model_load_from_file(path, params);
    if (!llama) {
        set_error(fmt::format("failed to load model: {}", path));
        return nullptr;
    }

    // 包装成 qmd_model
    auto* model = new (std::nothrow) qmd_model{
        .llama        = llama,
        .vocab        = llama_model_get_vocab(llama),
        .n_embd       = llama_model_n_embd(llama),
        .n_ctx_train  = llama_model_n_ctx_train(llama),
        .has_encoder  = llama_model_has_encoder(llama),
        .path         = path,
    };

    if (!model) {
        llama_model_free(llama);
        set_error("out of memory allocating qmd_model");
        return nullptr;
    }

    return model;
}

void qmd_model_free(qmd_model_t* model) {
    if (!model) return;
    if (model->llama) llama_model_free(model->llama);
    delete model;
}

int32_t qmd_model_n_embd(const qmd_model_t* model) {
    return model ? model->n_embd : 0;
}

bool qmd_model_has_encoder(const qmd_model_t* model) {
    return model && model->has_encoder;
}

int32_t qmd_model_n_ctx_train(const qmd_model_t* model) {
    return model ? model->n_ctx_train : 0;
}

// ─── 上下文生命周期 ───────────────────────────────────

qmd_ctx_t* qmd_ctx_create(qmd_model_t* model, qmd_ctx_config_t cfg) {
    if (!model) {
        set_error("model is null");
        return nullptr;
    }

    auto params = llama_context_default_params();

    // 上下文长度
    uint32_t n_ctx = cfg.n_ctx > 0 ? cfg.n_ctx : 2048;
    params.n_ctx = n_ctx;

    // 线程
    if (cfg.n_threads > 0) {
        params.n_threads       = cfg.n_threads;
        params.n_threads_batch = cfg.n_threads;
    }

    params.pooling_type = static_cast<enum llama_pooling_type>(cfg.pooling_type);
    params.embeddings   = cfg.embeddings;

    auto* llama = llama_init_from_model(model->llama, params);
    if (!llama) {
        set_error("llama_init_from_model failed");
        return nullptr;
    }

    auto* ctx = new (std::nothrow) qmd_ctx{
        .model     = model,
        .llama     = llama,
        .token_buf = {},
    };

    if (!ctx) {
        llama_free(llama);
        set_error("out of memory allocating qmd_ctx");
        return nullptr;
    }

    // 预分配 token buffer（典型文本 8K tokens）
    ctx->token_buf.reserve(8192);

    return ctx;
}

void qmd_ctx_free(qmd_ctx_t* ctx) {
    if (!ctx) return;
    if (ctx->llama) llama_free(ctx->llama);
    delete ctx;
}

// ─── 嵌入 ─────────────────────────────────────────────

int qmd_embed(
    qmd_ctx_t*  ctx,
    const char* text,
    float*      out_embedding,
    int32_t     n_embd,
    bool        is_query)
{
    if (!ctx || !text || !out_embedding) return QMD_ERR_INVALID_ARG;
    if (n_embd != ctx->model->n_embd) {
        set_error(fmt::format("n_embd mismatch: got {}, expected {}",
                              n_embd, ctx->model->n_embd));
        return QMD_ERR_INVALID_ARG;
    }

    // 1. 构造输入文本（查询加 task prefix）
    // @see qmd:src/llm.ts:formatQueryForEmbedding
    std::string formatted;
    if (is_query) {
        formatted = fmt::format("task: search result | query: {}", text);
    } else {
        formatted = text;
    }

    // 2. 分词
    auto& tokens = ctx->token_buf;
    tokens.clear();

    int32_t text_len = static_cast<int32_t>(formatted.size());
    int32_t max_tokens = text_len + 16;  // 留余量
    tokens.resize(max_tokens);

    int32_t n_tokens = llama_tokenize(
        ctx->model->vocab,
        formatted.data(), text_len,
        tokens.data(), max_tokens,
        /*add_special=*/true, /*parse_special=*/false);

    if (n_tokens < 0) {
        // buffer 不够，按返回的所需大小重新分配
        max_tokens = -n_tokens + 4;
        tokens.resize(max_tokens);
        n_tokens = llama_tokenize(
            ctx->model->vocab,
            formatted.data(), text_len,
            tokens.data(), max_tokens,
            true, false);
    }

    if (n_tokens <= 0) {
        set_error(fmt::format("tokenize failed: n_tokens={}", n_tokens));
        return QMD_ERR_TOKENIZE;
    }

    tokens.resize(n_tokens);

    // 3. 构造 batch
    auto batch = llama_batch_get_one(tokens.data(), n_tokens);

    // 4. 推理（encoder-only 用 encode，否则 decode）
    int32_t rc;
    if (ctx->model->has_encoder) {
        rc = llama_encode(ctx->llama, batch);
    } else {
        rc = llama_decode(ctx->llama, batch);
    }

    if (rc != 0) {
        set_error(fmt::format("encode/decode failed: rc={}", rc));
        return QMD_ERR_ENCODE;
    }

    // 5. 取嵌入向量（pooled，seq_id = 0）
    float* embd = llama_get_embeddings_seq(ctx->llama, 0);
    if (!embd) {
        set_error("llama_get_embeddings_seq returned null");
        return QMD_ERR_NO_EMBEDDING;
    }

    // 6. L2 归一化（cosine distance 需要单位向量）
    std::memcpy(out_embedding, embd, n_embd * sizeof(float));

    float norm_sq = 0.0f;
    for (int32_t i = 0; i < n_embd; ++i) {
        norm_sq += out_embedding[i] * out_embedding[i];
    }
    float inv_norm = 1.0f / std::sqrt(norm_sq + 1e-12f);
    for (int32_t i = 0; i < n_embd; ++i) {
        out_embedding[i] *= inv_norm;
    }

    return QMD_OK;
}

int qmd_embed_batch(
    qmd_model_t*  model,
    qmd_ctx_t**   contexts,
    int32_t       n_contexts,
    const char**  texts,
    int32_t       n_texts,
    float*        out_embeddings,
    int32_t       n_embd,
    bool          is_query)
{
    if (!model || !contexts || !texts || !out_embeddings) return QMD_ERR_INVALID_ARG;
    if (n_contexts <= 0 || n_texts <= 0) return QMD_ERR_INVALID_ARG;
    if (n_embd != model->n_embd) {
        set_error(fmt::format("n_embd mismatch: got {}, expected {}", n_embd, model->n_embd));
        return QMD_ERR_INVALID_ARG;
    }

    // 使用线程池并行嵌入
    std::vector<std::thread> threads;
    std::vector<int> results(n_texts, QMD_OK);

    for (int32_t i = 0; i < n_texts; ++i) {
        int32_t ctx_idx = i % n_contexts; // 轮询分配 context
        threads.emplace_back([&, i, ctx_idx]() {
            results[i] = qmd_embed(
                contexts[ctx_idx],
                texts[i],
                out_embeddings + i * n_embd,
                n_embd,
                is_query
            );
        });
    }

    // 等待所有线程完成
    for (auto& t : threads) {
        if (t.joinable()) t.join();
    }

    // 检查是否有失败
    for (int32_t i = 0; i < n_texts; ++i) {
        if (results[i] != QMD_OK) {
            set_error(fmt::format("batch embed failed at index {}: {}", i, qmd_last_error()));
            return results[i];
        }
    }

    return QMD_OK;
}

// ─── Token 计数 ───────────────────────────────────────

int qmd_token_count(qmd_model_t* model, const char* text) {
    if (!model || !text) return QMD_ERR_INVALID_ARG;

    int32_t text_len = static_cast<int32_t>(std::strlen(text));
    int32_t n = llama_tokenize(model->vocab, text, text_len,
                               nullptr, 0, true, false);
    return n < 0 ? -n : n;
}

// ─── 重排（Cross-Encoder Reranker） ─────────────────

int qmd_rerank(
    qmd_ctx_t*  ctx,
    const char* query,
    const char* document,
    float*      out_score)
{
    if (!ctx || !query || !document || !out_score) return QMD_ERR_INVALID_ARG;

    // Qwen3-Reranker 输入格式：query + document（cross-encoder）
    // 使用简单的拼接格式，后续可根据模型 chat template 调整
    std::string formatted = fmt::format(
        "query: {}\ndocument: {}", query, document);

    // 分词
    auto& tokens = ctx->token_buf;
    tokens.clear();

    int32_t text_len = static_cast<int32_t>(formatted.size());
    int32_t max_tokens = text_len + 16;
    tokens.resize(max_tokens);

    int32_t n_tokens = llama_tokenize(
        ctx->model->vocab,
        formatted.data(), text_len,
        tokens.data(), max_tokens,
        true, false);

    if (n_tokens < 0) {
        max_tokens = -n_tokens + 4;
        tokens.resize(max_tokens);
        n_tokens = llama_tokenize(
            ctx->model->vocab,
            formatted.data(), text_len,
            tokens.data(), max_tokens,
            true, false);
    }

    if (n_tokens <= 0) {
        set_error(fmt::format("rerank tokenize failed: n_tokens={}", n_tokens));
        return QMD_ERR_TOKENIZE;
    }

    tokens.resize(n_tokens);

    // Reranker 是 decoder-only 模型，用 decode
    auto batch = llama_batch_get_one(tokens.data(), n_tokens);
    int32_t rc = llama_decode(ctx->llama, batch);
    if (rc != 0) {
        set_error(fmt::format("rerank decode failed: rc={}", rc));
        return QMD_ERR_ENCODE;
    }

    // 取最后一个 token 的 logits
    float* logits = llama_get_logits_ith(ctx->llama, n_tokens - 1);
    if (!logits) {
        set_error("llama_get_logits_ith returned null");
        return QMD_ERR_NO_EMBEDDING;
    }

    // 简化实现：取所有 logit 的 softmax，找最大值
    // 生产版本应该找 "yes"/"no" token 的 logit 差
    int32_t n_vocab = llama_vocab_n_tokens(ctx->model->vocab);
    float max_logit = logits[0];
    for (int32_t i = 1; i < n_vocab && i < 152064; i++) {
        if (logits[i] > max_logit) max_logit = logits[i];
    }

    // sigmoid 归一化到 [0, 1]
    *out_score = 1.0f / (1.0f + std::exp(-max_logit));

    return QMD_OK;
}

// ─── 文本生成（Grammar 约束） ───────────────────────

int qmd_generate(
    qmd_ctx_t*  ctx,
    const char* prompt,
    const char* grammar_bnf,
    char*       out_text,
    int32_t     out_max,
    int32_t     max_tokens,
    float       temperature,
    float       top_p)
{
    if (!ctx || !prompt || !out_text || out_max <= 0) return QMD_ERR_INVALID_ARG;

    // 分词 prompt
    auto& tokens = ctx->token_buf;
    tokens.clear();

    int32_t prompt_len = static_cast<int32_t>(std::strlen(prompt));
    int32_t max_prompt_tokens = prompt_len + 16;
    tokens.resize(max_prompt_tokens);

    int32_t n_prompt = llama_tokenize(
        ctx->model->vocab,
        prompt, prompt_len,
        tokens.data(), max_prompt_tokens,
        true, false);

    if (n_prompt < 0) {
        max_prompt_tokens = -n_prompt + 4;
        tokens.resize(max_prompt_tokens);
        n_prompt = llama_tokenize(
            ctx->model->vocab,
            prompt, prompt_len,
            tokens.data(), max_prompt_tokens,
            true, false);
    }

    if (n_prompt <= 0) {
        set_error(fmt::format("generate tokenize failed: n_tokens={}", n_prompt));
        return QMD_ERR_TOKENIZE;
    }

    tokens.resize(n_prompt);

    // Decode prompt
    auto prompt_batch = llama_batch_get_one(tokens.data(), n_prompt);
    int32_t rc = llama_decode(ctx->llama, prompt_batch);
    if (rc != 0) {
        set_error(fmt::format("generate prompt decode failed: rc={}", rc));
        return QMD_ERR_ENCODE;
    }

    // 构建 sampler chain
    auto chain_params = llama_sampler_chain_default_params();
    auto* chain = llama_sampler_chain_init(chain_params);

    // Grammar 约束（如果提供）
    if (grammar_bnf && std::strlen(grammar_bnf) > 0) {
        auto* grammar_smpl = llama_sampler_init_grammar(
            ctx->model->vocab, grammar_bnf, "root");
        if (grammar_smpl) {
            llama_sampler_chain_add(chain, grammar_smpl);
        }
    }

    // Temperature + top-p sampling
    if (temperature > 0.0f) {
        llama_sampler_chain_add(chain, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(chain, llama_sampler_init_top_p(top_p, 1));
        llama_sampler_chain_add(chain, llama_sampler_init_dist(42));
    } else {
        // Greedy sampling
        llama_sampler_chain_add(chain, llama_sampler_init_greedy());
    }

    // 逐 token 生成
    int32_t out_offset = 0;

    for (int32_t i = 0; i < max_tokens; i++) {
        llama_token new_token = llama_sampler_sample(chain, ctx->llama, -1);

        // EOS 检测
        if (llama_vocab_is_eog(ctx->model->vocab, new_token)) break;

        // Detokenize 单个 token
        char piece[256];
        int32_t piece_len = llama_token_to_piece(
            ctx->model->vocab, new_token, piece, sizeof(piece), 0, false);

        if (piece_len > 0 && out_offset + piece_len < out_max - 1) {
            std::memcpy(out_text + out_offset, piece, piece_len);
            out_offset += piece_len;
        }

        // Feed back for next token
        auto gen_batch = llama_batch_get_one(&new_token, 1);
        rc = llama_decode(ctx->llama, gen_batch);
        if (rc != 0) {
            set_error(fmt::format("generate decode failed at token {}: rc={}", i, rc));
            llama_sampler_free(chain);
            return QMD_ERR_ENCODE;
        }
    }

    out_text[out_offset] = '\0';
    llama_sampler_free(chain);

    return out_offset;  // 返回生成的字节数
}

// ─── 错误处理 ─────────────────────────────────────────

const char* qmd_last_error(void) {
    return g_last_error.empty() ? "no error" : g_last_error.c_str();
}
