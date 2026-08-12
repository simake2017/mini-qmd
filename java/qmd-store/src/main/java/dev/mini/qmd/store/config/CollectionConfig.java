package dev.mini.qmd.store.config;

import java.util.List;
import java.util.Map;

/**
 * YAML 配置文件模型 — 对应 ~/.config/qmd/index.yml。
 * <p>
 * 示例配置：
 * <pre>{@code
 * global_context: "This is my knowledge base"
 * collections:
 *   notes:
 *     path: /home/user/notes
 *     pattern: "** /*.md"
 *     ignore: ["Sessions/**"]
 *     context:
 *       /: "Personal notes"
 *       /work: "Work-related notes"
 *     update: "git pull --ff-only"
 *     includeByDefault: true
 *   docs:
 *     path: /home/user/docs
 *     pattern: "** /*.md"
 * models:
 *   embed: "hf:ggml-org/embeddinggemma-300M-GGUF/embeddinggemma-300M-Q8_0.gguf"
 *   rerank: "hf:ggml-org/Qwen3-Reranker-0.6B-Q8_0-GGUF/qwen3-reranker-0.6b-q8_0.gguf"
 *   generate: "hf:tobil/qmd-query-expansion-1.7B-gguf/qmd-query-expansion-1.7B-q4_k_m.gguf"
 * }</pre>
 *
 * @see YamlConfigLoader
 */
public record CollectionConfig(
        String globalContext,
        String editorUri,
        Map<String, Collection> collections,
        ModelsConfig models
) {
    /**
     * 单个集合配置。
     *
     * @param path             绝对路径
     * @param pattern          glob 模式（如 "** /*.md"）
     * @param ignore           排除的 glob 模式列表
     * @param context          路径级上下文映射（路径前缀 → 描述）
     * @param update           更新时执行的 bash 命令
     * @param includeByDefault 是否默认包含在查询中
     */
    public record Collection(
            String path,
            String pattern,
            List<String> ignore,
            Map<String, String> context,
            String update,
            Boolean includeByDefault
    ) {
        /** 默认 glob 模式 */
        public String effectivePattern() {
            return pattern != null ? pattern : "**/*.md";
        }

        /** 是否默认包含 */
        public boolean isIncludeByDefault() {
            return includeByDefault == null || includeByDefault;
        }
    }

    /**
     * 模型配置。
     */
    public record ModelsConfig(
            String embed,
            String rerank,
            String generate
    ) {}

    /**
     * 空配置（无集合）。
     */
    public static CollectionConfig empty() {
        return new CollectionConfig(null, null, Map.of(), null);
    }
}
