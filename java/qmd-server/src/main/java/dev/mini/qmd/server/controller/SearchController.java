package dev.mini.qmd.server.controller;

import dev.mini.qmd.llm.DaemonIpcLlmSession;
import dev.mini.qmd.search.HybridSearch;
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
 * 搜索 REST API — 提供 BM25、向量、混合搜索接口。
 * <p>
 * 端点：
 * <ul>
 *   <li>GET /api/search?q=query&mode=hybrid&limit=10 — 混合搜索</li>
 *   <li>GET /api/search?q=query&mode=bm25 — BM25 关键词搜索</li>
 *   <li>GET /api/search?q=query&mode=vector — 向量语义搜索</li>
 * </ul>
 * <p>
 * 响应格式：
 * <pre>{@code
 * {
 *   "query": "React hooks",
 *   "mode": "hybrid",
 *   "results": [
 *     {"rank": 1, "score": 0.85, "file": "notes/react.md", "title": "React Hooks Guide"}
 *   ],
 *   "took_ms": 120
 * }
 * }</pre>
 */
@RestController
@RequestMapping("/api")
public class SearchController {

    private static final Logger log = LoggerFactory.getLogger(SearchController.class);

    @Autowired(required = false)
    private DaemonIpcLlmSession llmSession;

    @Autowired(required = false)
    private HybridSearch hybridSearch;

    @Autowired(required = false)
    private DocumentStore documentStore;

    /**
     * 统一搜索端点 — 支持 hybrid/bm25/vector 三种模式。
     *
     * @param query     查询文本
     * @param mode      搜索模式（hybrid/bm25/vector）
     * @param limit     返回结果数（默认 10）
     * @param collection 集合过滤（可选）
     */
    @GetMapping("/search")
    public Mono<Map<String, Object>> search(
            @RequestParam("q") String query,
            @RequestParam(value = "mode", defaultValue = "hybrid") String mode,
            @RequestParam(value = "limit", defaultValue = "10") int limit,
            @RequestParam(value = "collection", required = false) String collection) {

        long start = System.nanoTime();

        return Mono.fromCallable(() -> {
            log.info("Search request: q='{}', mode={}, limit={}, collection={}",
                    query, mode, limit, collection);

            List<Map<String, Object>> results;

            switch (mode) {
                case "bm25":
                    if (documentStore != null) {
                        var searchResults = documentStore.searchFTS(query, limit, collection);
                        results = searchResults.stream()
                                .map(r -> Map.<String, Object>of(
                                        "file", r.document().displayPath(),
                                        "title", r.document().title(),
                                        "score", r.score(),
                                        "source", "bm25"
                                ))
                                .collect(Collectors.toList());
                    } else {
                        results = List.of();
                    }
                    break;

                case "hybrid":
                default:
                    if (hybridSearch != null) {
                        var hybridResults = hybridSearch.search(query, limit, collection);
                        results = hybridResults.stream()
                                .map(h -> Map.<String, Object>of(
                                        "rank", h.rank(),
                                        "file", h.document().displayPath(),
                                        "title", h.document().title(),
                                        "score", h.score(),
                                        "rrfScore", h.rrfScore(),
                                        "rerankScore", h.rerankScore()
                                ))
                                .collect(Collectors.toList());
                    } else {
                        results = List.of();
                    }
                    break;
            }

            long tookMs = (System.nanoTime() - start) / 1_000_000;

            return Map.<String, Object>of(
                    "query", query,
                    "mode", mode,
                    "results", results,
                    "count", results.size(),
                    "took_ms", tookMs
            );
        });
    }

    /**
     * 嵌入文本 — 返回向量。
     */
    @PostMapping("/embed")
    public Mono<Map<String, Object>> embed(@RequestBody Map<String, Object> request) {
        return Mono.fromCallable(() -> {
            if (llmSession == null) {
                return Map.<String, Object>of("error", "LLM session not available");
            }

            String text = (String) request.get("text");
            boolean isQuery = Boolean.TRUE.equals(request.get("is_query"));

            if (text == null || text.isBlank()) {
                return Map.<String, Object>of("error", "text is required");
            }

            long start = System.nanoTime();
            float[] embedding = llmSession.embed(text, isQuery);
            long tookMs = (System.nanoTime() - start) / 1_000_000;

            // float[] → List<Double> for JSON
            List<Double> vec = new java.util.ArrayList<>(embedding.length);
            for (float v : embedding) vec.add((double) v);

            return Map.<String, Object>of(
                    "text", text,
                    "is_query", isQuery,
                    "embedding", vec,
                    "dimension", embedding.length,
                    "took_ms", tookMs
            );
        });
    }

    /**
     * 重排 — 对 query-document 对打分。
     */
    @PostMapping("/rerank")
    public Mono<Map<String, Object>> rerank(@RequestBody Map<String, Object> request) {
        return Mono.fromCallable(() -> {
            if (llmSession == null) {
                return Map.<String, Object>of("error", "LLM session not available");
            }

            String query = (String) request.get("query");
            String document = (String) request.get("document");

            if (query == null || document == null) {
                return Map.<String, Object>of("error", "query and document are required");
            }

            long start = System.nanoTime();
            float score = llmSession.rerank(query, document);
            long tookMs = (System.nanoTime() - start) / 1_000_000;

            return Map.<String, Object>of(
                    "query", query,
                    "document", document,
                    "score", score,
                    "took_ms", tookMs
            );
        });
    }

    /**
     * 文本生成（可选 grammar 约束）。
     */
    @PostMapping("/generate")
    public Mono<Map<String, Object>> generate(@RequestBody Map<String, Object> request) {
        return Mono.fromCallable(() -> {
            if (llmSession == null) {
                return Map.<String, Object>of("error", "LLM session not available");
            }

            String prompt = (String) request.get("prompt");
            String grammar = (String) request.get("grammar");
            int maxTokens = request.containsKey("max_tokens")
                    ? ((Number) request.get("max_tokens")).intValue() : 100;

            if (prompt == null || prompt.isBlank()) {
                return Map.<String, Object>of("error", "prompt is required");
            }

            long start = System.nanoTime();
            String generated = llmSession.generate(prompt, grammar, maxTokens);
            long tookMs = (System.nanoTime() - start) / 1_000_000;

            return Map.<String, Object>of(
                    "prompt", prompt,
                    "generated", generated,
                    "took_ms", tookMs
            );
        });
    }

    /**
     * 健康检查 — 返回 LLM 状态。
     */
    @GetMapping("/status")
    public Mono<Map<String, Object>> status() {
        return Mono.fromCallable(() -> {
            boolean llmAvailable = llmSession != null;
            Map<String, Object> llmStatus = Map.of();

            if (llmAvailable) {
                try {
                    var statusNode = llmSession.status();
                    llmStatus = Map.of(
                            "embed_loaded", statusNode.get("embed_model_loaded").asBoolean(),
                            "reranker_loaded", statusNode.get("reranker_model_loaded").asBoolean(),
                            "generator_loaded", statusNode.get("generator_model_loaded").asBoolean(),
                            "version", statusNode.get("version").asText()
                    );
                } catch (Exception e) {
                    llmStatus = Map.of("error", e.getMessage());
                }
            }

            return Map.<String, Object>of(
                    "server", "mini-qmd",
                    "llm_available", llmAvailable,
                    "llm", llmStatus,
                    "search_available", hybridSearch != null,
                    "store_available", documentStore != null
            );
        });
    }
}
