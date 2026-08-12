package dev.mini.qmd.server.controller;

import dev.mini.qmd.llm.DaemonIpcLlmSession;
import dev.mini.qmd.store.DocumentStore;
import dev.mini.qmd.store.VectorStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 集合管理 REST API。
 * <p>
 * 端点：
 * <ul>
 *   <li>POST /api/collections — 添加集合（含索引 + 嵌入）</li>
 *   <li>GET /api/collections — 列出集合</li>
 *   <li>GET /api/collections/{name} — 集合详情</li>
 *   <li>DELETE /api/collections/{name} — 删除集合</li>
 *   <li>PUT /api/collections/{name}/rename — 重命名</li>
 *   <li>POST /api/collections/{name}/reindex — 重新索引</li>
 *   <li>POST /api/collections/{name}/embed — 生成嵌入</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/collections")
public class CollectionController {

    private static final Logger log = LoggerFactory.getLogger(CollectionController.class);

    @Autowired(required = false)
    private DocumentStore documentStore;

    @Autowired(required = false)
    private VectorStore vectorStore;

    @Autowired(required = false)
    private DaemonIpcLlmSession llmSession;

    /**
     * 添加集合并索引。
     */
    @PostMapping
    public Mono<Map<String, Object>> addCollection(@RequestBody Map<String, Object> request) {
        return Mono.fromCallable(() -> {
            if (documentStore == null) {
                return Map.<String, Object>of("error", "DocumentStore not available");
            }

            String name = (String) request.get("name");
            String path = (String) request.get("path");
            String pattern = (String) request.getOrDefault("pattern", "**/*.md");

            if (name == null || path == null) {
                return Map.<String, Object>of("error", "name and path are required");
            }

            long start = System.nanoTime();

            // 注册集合
            documentStore.upsertCollection(name, path, pattern, null, true, null, null);

            // 索引
            var result = documentStore.reindexCollection(name, Path.of(path), pattern);

            long tookMs = (System.nanoTime() - start) / 1_000_000;

            return Map.<String, Object>of(
                    "name", name,
                    "path", path,
                    "pattern", pattern,
                    "indexed", result.indexed(),
                    "updated", result.updated(),
                    "unchanged", result.unchanged(),
                    "removed", result.removed(),
                    "took_ms", tookMs
            );
        });
    }

    /**
     * 列出所有集合。
     */
    @GetMapping
    public Mono<List<Map<String, Object>>> listCollections() {
        return Mono.fromCallable(() -> {
            if (documentStore == null) return List.of();

            var names = documentStore.listCollections();
            return names.stream()
                    .map(name -> {
                        var info = documentStore.getCollectionInfo(name);
                        if (info == null) return Map.<String, Object>of("name", name);
                        return Map.<String, Object>of(
                                "name", info.name(),
                                "path", info.path(),
                                "pattern", info.pattern(),
                                "documentCount", info.documentCount(),
                                "includeByDefault", info.includeByDefault()
                        );
                    })
                    .collect(Collectors.toList());
        });
    }

    /**
     * 集合详情。
     */
    @GetMapping("/{name}")
    public Mono<Map<String, Object>> getCollection(@PathVariable String name) {
        return Mono.fromCallable(() -> {
            if (documentStore == null) {
                return Map.<String, Object>of("error", "DocumentStore not available");
            }

            var info = documentStore.getCollectionInfo(name);
            if (info == null) {
                return Map.<String, Object>of("error", "Collection not found: " + name);
            }

            return Map.<String, Object>of(
                    "name", info.name(),
                    "path", info.path(),
                    "pattern", info.pattern(),
                    "documentCount", info.documentCount(),
                    "includeByDefault", info.includeByDefault(),
                    "updateCommand", info.updateCommand() != null ? info.updateCommand() : "",
                    "context", info.context() != null ? info.context() : ""
            );
        });
    }

    /**
     * 删除集合。
     */
    @DeleteMapping("/{name}")
    public Mono<Map<String, Object>> deleteCollection(@PathVariable String name) {
        return Mono.fromCallable(() -> {
            if (documentStore == null) {
                return Map.<String, Object>of("error", "DocumentStore not available");
            }

            boolean deleted = documentStore.removeCollection(name);
            return Map.<String, Object>of(
                    "name", name,
                    "deleted", deleted
            );
        });
    }

    /**
     * 重命名集合。
     */
    @PutMapping("/{name}/rename")
    public Mono<Map<String, Object>> renameCollection(
            @PathVariable String name,
            @RequestBody Map<String, String> request) {
        return Mono.fromCallable(() -> {
            if (documentStore == null) {
                return Map.<String, Object>of("error", "DocumentStore not available");
            }

            String newName = request.get("newName");
            if (newName == null) {
                return Map.<String, Object>of("error", "newName is required");
            }

            boolean renamed = documentStore.renameCollection(name, newName);
            return Map.<String, Object>of(
                    "oldName", name,
                    "newName", newName,
                    "renamed", renamed
            );
        });
    }

    /**
     * 重新索引集合。
     */
    @PostMapping("/{name}/reindex")
    public Mono<Map<String, Object>> reindexCollection(@PathVariable String name) {
        return Mono.fromCallable(() -> {
            if (documentStore == null) {
                return Map.<String, Object>of("error", "DocumentStore not available");
            }

            var info = documentStore.getCollectionInfo(name);
            if (info == null) {
                return Map.<String, Object>of("error", "Collection not found: " + name);
            }

            long start = System.nanoTime();
            var result = documentStore.reindexCollection(name, Path.of(info.path()), info.pattern());
            long tookMs = (System.nanoTime() - start) / 1_000_000;

            return Map.<String, Object>of(
                    "name", name,
                    "indexed", result.indexed(),
                    "updated", result.updated(),
                    "unchanged", result.unchanged(),
                    "removed", result.removed(),
                    "took_ms", tookMs
            );
        });
    }

    /**
     * 生成嵌入。
     */
    @PostMapping("/{name}/embed")
    public Mono<Map<String, Object>> embedCollection(@PathVariable String name) {
        return Mono.fromCallable(() -> {
            if (vectorStore == null || llmSession == null) {
                return Map.<String, Object>of("error", "VectorStore or LLM not available");
            }

            long start = System.nanoTime();
            int count = vectorStore.generateEmbeddings(name, llmSession, "daemon-v1");
            long tookMs = (System.nanoTime() - start) / 1_000_000;

            return Map.<String, Object>of(
                    "name", name,
                    "chunksEmbedded", count,
                    "took_ms", tookMs
            );
        });
    }
}
