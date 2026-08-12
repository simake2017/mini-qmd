/**
 * qmd-cli — 阶段 0 最小可用 CLI
 *
 * 当前支持的命令：
 *   qmd-cli embed <model-path> <text> [--query]
 *   qmd-cli version
 *
 * 输出：嵌入向量（float 数组，每行一个）或版本字符串
 */
#include "qmd/engine.h"

#include <fmt/format.h>

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <iostream>
#include <string>
#include <vector>

static void print_usage() {
    fmt::print(stderr,
        "Usage:\n"
        "  qmd-cli version\n"
        "  qmd-cli embed <model-path> <text> [--query]\n"
        "  qmd-cli rerank <model-path> <query> <document>\n"
        "  qmd-cli generate <model-path> <prompt> [max-tokens]\n");
}

static int cmd_version() {
    fmt::print("qmd-engine {}\n", qmd_engine_version());
    return 0;
}

static int cmd_embed(int argc, char** argv) {
    if (argc < 4) {
        fmt::print(stderr, "Error: embed requires <model-path> and <text>\n");
        print_usage();
        return 1;
    }

    const char* model_path = argv[2];
    const char* text       = argv[3];
    bool is_query          = (argc > 4 && std::strcmp(argv[4], "--query") == 0);

    // 初始化引擎
    if (qmd_engine_init() != QMD_OK) {
        fmt::print(stderr, "Error: engine init failed: {}\n", qmd_last_error());
        return 1;
    }

    // 加载模型
    auto cfg = qmd_model_default_config();
    qmd_model_t* model = qmd_model_load(model_path, cfg);
    if (!model) {
        fmt::print(stderr, "Error: model load failed: {}\n", qmd_last_error());
        return 1;
    }

    int32_t n_embd = qmd_model_n_embd(model);
    fmt::print(stderr, "[info] model loaded: n_embd={}, path={}\n", n_embd, model_path);

    // 创建上下文
    auto ctx_cfg = qmd_ctx_default_config();
    qmd_ctx_t* ctx = qmd_ctx_create(model, ctx_cfg);
    if (!ctx) {
        fmt::print(stderr, "Error: ctx create failed: {}\n", qmd_last_error());
        qmd_model_free(model);
        return 1;
    }

    // 嵌入
    std::vector<float> embedding(n_embd);
    int rc = qmd_embed(ctx, text, embedding.data(), n_embd, is_query);
    if (rc != QMD_OK) {
        fmt::print(stderr, "Error: embed failed (rc={}): {}\n", rc, qmd_last_error());
        qmd_ctx_free(ctx);
        qmd_model_free(model);
        return 1;
    }

    // 输出向量（每行一个 float，便于 Java 解析）
    for (float v : embedding) {
        fmt::print("{:.8f}\n", v);
    }

    // 清理
    qmd_ctx_free(ctx);
    qmd_model_free(model);
    qmd_engine_shutdown();
    return 0;
}

static int cmd_rerank(int argc, char** argv) {
    if (argc < 5) {
        fmt::print(stderr, "Error: rerank requires <model-path>, <query>, and <document>\n");
        print_usage();
        return 1;
    }

    const char* model_path = argv[2];
    const char* query      = argv[3];
    const char* document   = argv[4];

    if (qmd_engine_init() != QMD_OK) {
        fmt::print(stderr, "Error: engine init failed: {}\n", qmd_last_error());
        return 1;
    }

    auto cfg = qmd_model_default_config();
    qmd_model_t* model = qmd_model_load(model_path, cfg);
    if (!model) {
        fmt::print(stderr, "Error: model load failed: {}\n", qmd_last_error());
        return 1;
    }

    fmt::print(stderr, "[info] reranker loaded: path={}\n", model_path);

    // Reranker context: embeddings=false
    auto ctx_cfg = qmd_ctx_default_config();
    ctx_cfg.embeddings = false;
    qmd_ctx_t* ctx = qmd_ctx_create(model, ctx_cfg);
    if (!ctx) {
        fmt::print(stderr, "Error: ctx create failed: {}\n", qmd_last_error());
        qmd_model_free(model);
        return 1;
    }

    float score = 0.0f;
    int rc = qmd_rerank(ctx, query, document, &score);
    if (rc != QMD_OK) {
        fmt::print(stderr, "Error: rerank failed (rc={}): {}\n", rc, qmd_last_error());
        qmd_ctx_free(ctx);
        qmd_model_free(model);
        return 1;
    }

    fmt::print("{:.6f}\n", score);

    qmd_ctx_free(ctx);
    qmd_model_free(model);
    qmd_engine_shutdown();
    return 0;
}

static int cmd_generate(int argc, char** argv) {
    if (argc < 4) {
        fmt::print(stderr, "Error: generate requires <model-path> and <prompt>\n");
        print_usage();
        return 1;
    }

    const char* model_path = argv[2];
    const char* prompt     = argv[3];
    int max_tokens         = (argc > 4) ? std::atoi(argv[4]) : 100;

    if (qmd_engine_init() != QMD_OK) {
        fmt::print(stderr, "Error: engine init failed: {}\n", qmd_last_error());
        return 1;
    }

    auto cfg = qmd_model_default_config();
    qmd_model_t* model = qmd_model_load(model_path, cfg);
    if (!model) {
        fmt::print(stderr, "Error: model load failed: {}\n", qmd_last_error());
        return 1;
    }

    fmt::print(stderr, "[info] generator loaded: path={}\n", model_path);

    auto ctx_cfg = qmd_ctx_default_config();
    ctx_cfg.embeddings = false;
    qmd_ctx_t* ctx = qmd_ctx_create(model, ctx_cfg);
    if (!ctx) {
        fmt::print(stderr, "Error: ctx create failed: {}\n", qmd_last_error());
        qmd_model_free(model);
        return 1;
    }

    char out_text[8192];
    int rc = qmd_generate(ctx, prompt, nullptr, out_text, sizeof(out_text),
                          max_tokens, 0.7f, 0.9f);
    if (rc < 0) {
        fmt::print(stderr, "Error: generate failed (rc={}): {}\n", rc, qmd_last_error());
        qmd_ctx_free(ctx);
        qmd_model_free(model);
        return 1;
    }

    fmt::print("{}\n", out_text);

    qmd_ctx_free(ctx);
    qmd_model_free(model);
    qmd_engine_shutdown();
    return 0;
}

int main(int argc, char** argv) {
    if (argc < 2) {
        print_usage();
        return 1;
    }

    const char* cmd = argv[1];

    if (std::strcmp(cmd, "version") == 0 || std::strcmp(cmd, "--version") == 0) {
        return cmd_version();
    }
    if (std::strcmp(cmd, "embed") == 0) {
        return cmd_embed(argc, argv);
    }
    if (std::strcmp(cmd, "rerank") == 0) {
        return cmd_rerank(argc, argv);
    }
    if (std::strcmp(cmd, "generate") == 0) {
        return cmd_generate(argc, argv);
    }

    fmt::print(stderr, "Unknown command: {}\n", cmd);
    print_usage();
    return 1;
}
