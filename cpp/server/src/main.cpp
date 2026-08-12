/**
 * qmd-engine-server — IPC daemon（长驻进程，模型常驻内存）
 *
 * 协议：JSON-RPC 2.0 over stdio
 * - 请求：单行 JSON
 * - 响应：单行 JSON
 *
 * 支持的 method：
 * - embed(text, is_query) → float[]
 * - rerank(query, document) → float
 * - generate(prompt, grammar, max_tokens) → string
 * - load_model(type, path) → void
 * - unload_model(type) → void
 * - status() → {models_loaded, ...}
 *
 * 架构优势（vs 阶段 0 的子进程模式）：
 * - 模型加载一次（~1-2s），后续调用 ~10ms
 * - 多客户端可共享同一 daemon
 * - VRAM/内存利用率高
 */
#include "qmd/engine.h"

#include <nlohmann/json.hpp>

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <iostream>
#include <string>
#include <thread>
#include <unordered_map>

using json = nlohmann::json;

// ─── 模型池 ─────────────────────────────────────────

static qmd_model_t* g_embed_model = nullptr;
static qmd_ctx_t*   g_embed_ctx   = nullptr;
static std::vector<qmd_ctx_t*> g_embed_contexts;  // 多 context 并行
static int32_t g_embed_n_contexts = 1;  // 默认 1 个 context

static qmd_model_t* g_reranker_model = nullptr;
static qmd_ctx_t*   g_reranker_ctx   = nullptr;

static qmd_model_t* g_generator_model = nullptr;
static qmd_ctx_t*   g_generator_ctx   = nullptr;

// ─── JSON-RPC 工具 ─────────────────────────────────

static json make_response(const json& id, const json& result) {
    return {{"jsonrpc", "2.0"}, {"id", id}, {"result", result}};
}

static json make_error(const json& id, int code, const std::string& message) {
    return {{"jsonrpc", "2.0"}, {"id", id}, {"error", {{"code", code}, {"message", message}}}};
}

// ─── 命令处理 ──────────────────────────────────────

static json handle_load_model(const json& id, const json& params) {
    std::string type = params.value("type", "");
    std::string path = params.value("path", "");

    if (type.empty() || path.empty()) {
        return make_error(id, -32602, "params requires 'type' and 'path'");
    }

    auto cfg = qmd_model_default_config();

    if (type == "embed") {
        // 清理旧模型和 contexts
        if (g_embed_model) {
            for (auto* ctx : g_embed_contexts) {
                qmd_ctx_free(ctx);
            }
            g_embed_contexts.clear();
            qmd_model_free(g_embed_model);
        }

        g_embed_model = qmd_model_load(path.c_str(), cfg);
        if (!g_embed_model) {
            return make_error(id, -32000, qmd_last_error());
        }

        // 创建多个 contexts（并行嵌入）
        g_embed_n_contexts = params.value("n_contexts", 1);
        auto ctx_cfg = qmd_ctx_default_config();

        for (int32_t i = 0; i < g_embed_n_contexts; ++i) {
            auto* ctx = qmd_ctx_create(g_embed_model, ctx_cfg);
            if (!ctx) {
                return make_error(id, -32000, qmd_last_error());
            }
            g_embed_contexts.push_back(ctx);
        }

        g_embed_ctx = g_embed_contexts[0];  // 向后兼容
        std::cerr << "[server] Created " << g_embed_n_contexts << " embed contexts" << std::endl;
    } else if (type == "reranker") {
        if (g_reranker_model) {
            qmd_ctx_free(g_reranker_ctx);
            qmd_model_free(g_reranker_model);
        }
        g_reranker_model = qmd_model_load(path.c_str(), cfg);
        if (!g_reranker_model) {
            return make_error(id, -32000, qmd_last_error());
        }
        auto ctx_cfg = qmd_ctx_default_config();
        ctx_cfg.embeddings = false;
        g_reranker_ctx = qmd_ctx_create(g_reranker_model, ctx_cfg);
        if (!g_reranker_ctx) {
            return make_error(id, -32000, qmd_last_error());
        }
    } else if (type == "generator") {
        if (g_generator_model) {
            qmd_ctx_free(g_generator_ctx);
            qmd_model_free(g_generator_model);
        }
        g_generator_model = qmd_model_load(path.c_str(), cfg);
        if (!g_generator_model) {
            return make_error(id, -32000, qmd_last_error());
        }
        auto ctx_cfg = qmd_ctx_default_config();
        ctx_cfg.embeddings = false;
        g_generator_ctx = qmd_ctx_create(g_generator_model, ctx_cfg);
        if (!g_generator_ctx) {
            return make_error(id, -32000, qmd_last_error());
        }
    } else {
        return make_error(id, -32602, "unknown model type: " + type);
    }

    return make_response(id, {{"status", "loaded"}, {"type", type}});
}

static json handle_embed(const json& id, const json& params) {
    if (!g_embed_model || !g_embed_ctx) {
        return make_error(id, -32000, "embed model not loaded");
    }

    std::string text = params.value("text", "");
    bool is_query = params.value("is_query", false);

    if (text.empty()) {
        return make_error(id, -32602, "params requires 'text'");
    }

    int32_t n_embd = qmd_model_n_embd(g_embed_model);
    std::vector<float> embedding(n_embd);

    int rc = qmd_embed(g_embed_ctx, text.c_str(), embedding.data(), n_embd, is_query);
    if (rc != QMD_OK) {
        return make_error(id, -32000, qmd_last_error());
    }

    return make_response(id, {{"embedding", embedding}, {"n_embd", n_embd}});
}

static json handle_batch_embed(const json& id, const json& params) {
    if (!g_embed_model || g_embed_contexts.empty()) {
        return make_error(id, -32000, "embed model not loaded");
    }

    auto texts = params.value("texts", std::vector<std::string>{});
    bool is_query = params.value("is_query", false);

    if (texts.empty()) {
        return make_error(id, -32602, "params requires 'texts' (non-empty array)");
    }

    int32_t n_embd = qmd_model_n_embd(g_embed_model);
    int32_t n_texts = static_cast<int32_t>(texts.size());
    std::vector<float> embeddings(n_texts * n_embd);

    // 构造 C 风格数组
    std::vector<const char*> text_ptrs(n_texts);
    for (int32_t i = 0; i < n_texts; ++i) {
        text_ptrs[i] = texts[i].c_str();
    }

    std::vector<qmd_ctx_t*> ctx_ptrs(g_embed_contexts.begin(), g_embed_contexts.end());

    int rc = qmd_embed_batch(
        g_embed_model,
        ctx_ptrs.data(),
        static_cast<int32_t>(ctx_ptrs.size()),
        text_ptrs.data(),
        n_texts,
        embeddings.data(),
        n_embd,
        is_query
    );

    if (rc != QMD_OK) {
        return make_error(id, -32000, qmd_last_error());
    }

    // 构造响应
    json embeddings_array = json::array();
    for (int32_t i = 0; i < n_texts; ++i) {
        std::vector<float> emb(embeddings.begin() + i * n_embd,
                               embeddings.begin() + (i + 1) * n_embd);
        embeddings_array.push_back(emb);
    }

    return make_response(id, {
        {"embeddings", embeddings_array},
        {"n_embd", n_embd},
        {"n_texts", n_texts},
        {"n_contexts", g_embed_n_contexts}
    });
}

static json handle_rerank(const json& id, const json& params) {
    if (!g_reranker_model || !g_reranker_ctx) {
        return make_error(id, -32000, "reranker model not loaded");
    }

    std::string query = params.value("query", "");
    std::string document = params.value("document", "");

    if (query.empty() || document.empty()) {
        return make_error(id, -32602, "params requires 'query' and 'document'");
    }

    float score = 0.0f;
    int rc = qmd_rerank(g_reranker_ctx, query.c_str(), document.c_str(), &score);
    if (rc != QMD_OK) {
        return make_error(id, -32000, qmd_last_error());
    }

    return make_response(id, {{"score", score}});
}

static json handle_generate(const json& id, const json& params) {
    if (!g_generator_model || !g_generator_ctx) {
        return make_error(id, -32000, "generator model not loaded");
    }

    std::string prompt = params.value("prompt", "");
    std::string grammar = params.value("grammar", "");
    int32_t max_tokens = params.value("max_tokens", 100);

    if (prompt.empty()) {
        return make_error(id, -32602, "params requires 'prompt'");
    }

    char out_text[8192];
    int rc = qmd_generate(
        g_generator_ctx, prompt.c_str(),
        grammar.empty() ? nullptr : grammar.c_str(),
        out_text, sizeof(out_text),
        max_tokens, 0.7f, 0.9f);

    if (rc < 0) {
        return make_error(id, -32000, qmd_last_error());
    }

    return make_response(id, {{"text", std::string(out_text)}, {"bytes_generated", rc}});
}

static json handle_status(const json& id) {
    return make_response(id, {
        {"embed_model_loaded", g_embed_model != nullptr},
        {"reranker_model_loaded", g_reranker_model != nullptr},
        {"generator_model_loaded", g_generator_model != nullptr},
        {"version", qmd_engine_version()},
        {"gpu_available", false},  // TODO: detect GPU
        {"cpu_threads", std::thread::hardware_concurrency()}
    });
}

static json handle_token_count(const json& id, const json& params) {
    if (!g_embed_model) {
        return make_error(id, -32000, "embed model not loaded (needed for tokenizer)");
    }

    std::string text = params.value("text", "");
    if (text.empty()) {
        return make_error(id, -32602, "text is required");
    }

    int count = qmd_token_count(g_embed_model, text.c_str());
    if (count < 0) {
        return make_error(id, -32000, qmd_last_error());
    }

    return make_response(id, {{"count", count}});
}

static json handle_detect_gpu(const json& id) {
    qmd_gpu_info_t gpu_info;
    int rc = qmd_detect_gpu(&gpu_info);
    if (rc != QMD_OK) {
        return make_error(id, -32000, qmd_last_error());
    }

    const char* gpu_type_str = "none";
    switch (gpu_info.type) {
        case QMD_GPU_CUDA:   gpu_type_str = "cuda"; break;
        case QMD_GPU_METAL:  gpu_type_str = "metal"; break;
        case QMD_GPU_VULKAN: gpu_type_str = "vulkan"; break;
        case QMD_GPU_UNKNOWN: gpu_type_str = "unknown"; break;
        default: gpu_type_str = "none"; break;
    }

    return make_response(id, {
        {"gpu_type", gpu_type_str},
        {"gpu_name", gpu_info.name},
        {"vram_total_mb", gpu_info.vram_total_mb},
        {"vram_free_mb", gpu_info.vram_free_mb},
        {"gpu_layers_recommended", gpu_info.recommended_layers},
        {"cpu_threads", std::thread::hardware_concurrency()}
    });
}

// ─── 主循环 ────────────────────────────────────────

int main(int argc, char* argv[]) {
    // 解析命令行参数
    bool daemon_mode = false;
    for (int i = 1; i < argc; ++i) {
        std::string arg = argv[i];
        if (arg == "--daemon" || arg == "-d") {
            daemon_mode = true;
        } else if (arg == "--help" || arg == "-h") {
            std::cerr << "Usage: qmd-engine-server [--daemon|-d] [--help|-h]\n"
                      << "  --daemon, -d    Run in daemon mode (don't exit on stdin EOF)\n"
                      << "  --help, -h      Show this help\n";
            return 0;
        }
    }

    // 初始化引擎
    if (qmd_engine_init() != QMD_OK) {
        std::cerr << "Failed to initialize engine: " << qmd_last_error() << std::endl;
        return 1;
    }

    std::cerr << "[server] qmd-engine-server started, version " << qmd_engine_version() << std::endl;
    if (daemon_mode) {
        std::cerr << "[server] Running in daemon mode (won't exit on stdin EOF)\n";
    }

    std::string line;
    bool stdin_closed_reported = false;
    while (true) {
        if (!std::getline(std::cin, line)) {
            if (daemon_mode) {
                // Daemon 模式：stdin 关闭后继续运行（只报告一次）
                if (!stdin_closed_reported) {
                    std::cerr << "[server] stdin closed, continuing in daemon mode...\n";
                    stdin_closed_reported = true;
                }
                std::this_thread::sleep_for(std::chrono::seconds(1));
                continue;
            } else {
                // 正常模式：stdin 关闭后退出
                break;
            }
        }

        if (line.empty()) continue;

        json request;
        try {
            request = json::parse(line);
        } catch (const json::parse_error& e) {
            json err = make_error(nullptr, -32700, "Parse error: " + std::string(e.what()));
            std::cout << err.dump() << std::endl;
            continue;
        }

        // JSON-RPC 2.0 验证
        if (!request.contains("jsonrpc") || request["jsonrpc"] != "2.0") {
            json err = make_error(request.value("id", nullptr), -32600, "Invalid Request");
            std::cout << err.dump() << std::endl;
            continue;
        }

        std::string method = request.value("method", "");
        json id = request.contains("id") ? request["id"] : json(nullptr);
        json params = request.contains("params") ? request["params"] : json::object();

        json response;

        if (method == "load_model") {
            response = handle_load_model(id, params);
        } else if (method == "embed") {
            response = handle_embed(id, params);
        } else if (method == "batch_embed") {
            response = handle_batch_embed(id, params);
        } else if (method == "rerank") {
            response = handle_rerank(id, params);
        } else if (method == "generate") {
            response = handle_generate(id, params);
        } else if (method == "status") {
            response = handle_status(id);
        } else if (method == "detect_gpu") {
            response = handle_detect_gpu(id);
        } else if (method == "token_count") {
            response = handle_token_count(id, params);
        } else {
            response = make_error(id, -32601, "Method not found: " + method);
        }

        std::cout << response.dump() << std::endl;
    }

    // 清理
    for (auto* ctx : g_embed_contexts) {
        qmd_ctx_free(ctx);
    }
    g_embed_contexts.clear();
    if (g_embed_model) qmd_model_free(g_embed_model);
    if (g_reranker_ctx) qmd_ctx_free(g_reranker_ctx);
    if (g_reranker_model) qmd_model_free(g_reranker_model);
    if (g_generator_ctx) qmd_ctx_free(g_generator_ctx);
    if (g_generator_model) qmd_model_free(g_generator_model);

    qmd_engine_shutdown();
    std::cerr << "[server] shutdown" << std::endl;

    return 0;
}
