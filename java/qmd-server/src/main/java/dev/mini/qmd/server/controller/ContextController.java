package dev.mini.qmd.server.controller;

import dev.mini.qmd.store.DocumentStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 上下文管理 REST API。
 * <p>
 * 端点：
 * <ul>
 *   <li>POST /api/context — 添加路径级上下文</li>
 *   <li>GET /api/context — 列出所有上下文</li>
 *   <li>DELETE /api/context — 删除上下文</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/context")
public class ContextController {

    private static final Logger log = LoggerFactory.getLogger(ContextController.class);

    @Autowired(required = false)
    private DocumentStore documentStore;

    /**
     * 添加路径级上下文。
     */
    @PostMapping
    public Mono<Map<String, Object>> addContext(@RequestBody Map<String, String> request) {
        return Mono.fromCallable(() -> {
            if (documentStore == null) {
                return Map.<String, Object>of("error", "DocumentStore not available");
            }

            String collection = request.get("collection");
            String path = request.get("path");
            String context = request.get("context");

            if (collection == null || path == null || context == null) {
                return Map.<String, Object>of("error", "collection, path, and context are required");
            }

            documentStore.addContext(collection, path, context);

            return Map.<String, Object>of(
                    "collection", collection,
                    "path", path,
                    "added", true
            );
        });
    }

    /**
     * 列出所有上下文。
     */
    @GetMapping
    public Mono<List<Map<String, Object>>> listContexts() {
        return Mono.fromCallable(() -> {
            if (documentStore == null) return List.of();

            String globalContext = documentStore.getGlobalContext();
            var entries = documentStore.listContexts();

            var result = entries.stream()
                    .map(entry -> Map.<String, Object>of(
                            "collection", entry.collection(),
                            "path", entry.path(),
                            "context", entry.context()
                    ))
                    .collect(Collectors.toCollection(java.util.ArrayList::new));

            // 添加全局上下文
            if (globalContext != null && !globalContext.isEmpty()) {
                result.addFirst(Map.of(
                        "collection", "*",
                        "path", "/",
                        "context", globalContext,
                        "type", "global"
                ));
            }

            return result;
        });
    }

    /**
     * 删除上下文。
     */
    @DeleteMapping
    public Mono<Map<String, Object>> deleteContext(@RequestBody Map<String, String> request) {
        return Mono.fromCallable(() -> {
            if (documentStore == null) {
                return Map.<String, Object>of("error", "DocumentStore not available");
            }

            String collection = request.get("collection");
            String path = request.get("path");

            if (collection == null || path == null) {
                return Map.<String, Object>of("error", "collection and path are required");
            }

            boolean deleted = documentStore.removeContext(collection, path);

            return Map.<String, Object>of(
                    "collection", collection,
                    "path", path,
                    "deleted", deleted
            );
        });
    }
}
