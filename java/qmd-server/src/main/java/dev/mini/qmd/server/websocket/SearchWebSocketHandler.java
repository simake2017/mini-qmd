package dev.mini.qmd.server.websocket;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.mini.qmd.search.HybridSearch;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.reactive.socket.WebSocketHandler;
import org.springframework.web.reactive.socket.WebSocketSession;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.Map;

/**
 * WebSocket 流式搜索处理器 — 实时推送搜索结果。
 * <p>
 * 协议：
 * <ul>
 *   <li>客户端发送：{@code {"query": "...", "limit": 10}}</li>
 *   <li>服务端推送：
 *     <ul>
 *       <li>{@code {"type": "result", "rank": 1, "file": "...", "score": 0.85, "snippet": "..."}}</li>
 *       <li>{@code {"type": "complete", "count": 10, "took_ms": 120}}</li>
 *       <li>{@code {"type": "error", "message": "..."}}</li>
 *     </ul>
 *   </li>
 * </ul>
 */
public class SearchWebSocketHandler implements WebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(SearchWebSocketHandler.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final HybridSearch hybridSearch;

    public SearchWebSocketHandler(HybridSearch hybridSearch) {
        this.hybridSearch = hybridSearch;
    }

    @Override
    public Mono<Void> handle(WebSocketSession session) {
        log.info("WebSocket connection opened: {}", session.getId());

        return session.send(
            session.receive()
                .map(msg -> {
                    try {
                        return JSON.readTree(msg.getPayloadAsText());
                    } catch (Exception e) {
                        log.error("Failed to parse WebSocket message: {}", e.getMessage());
                        return null;
                    }
                })
                .filter(msg -> msg != null)
                .flatMap(msg -> {
                    String query = msg.has("query") ? msg.get("query").asText() : "";
                    int limit = msg.has("limit") ? msg.get("limit").asInt() : 10;

                    if (query.isBlank()) {
                        return Flux.just(Map.of("type", "error", "message", "query is required"));
                    }

                    return streamSearchResults(query, limit);
                })
                .map(response -> {
                    try {
                        return session.textMessage(JSON.writeValueAsString(response));
                    } catch (Exception e) {
                        log.error("Failed to serialize WebSocket response: {}", e.getMessage());
                        return session.textMessage("{\"type\":\"error\",\"message\":\"serialization failed\"}");
                    }
                })
        ).doFinally(signal -> {
            log.info("WebSocket connection closed: {} ({})", session.getId(), signal);
        });
    }

    /**
     * 流式推送搜索结果。
     */
    private Flux<Map<String, Object>> streamSearchResults(String query, int limit) {
        long start = System.nanoTime();

        return Flux.defer(() -> {
            try {
                var results = hybridSearch.search(query, limit, null);
                long tookMs = (System.nanoTime() - start) / 1_000_000;

                // 逐个推送结果
                var resultFlux = Flux.fromIterable(results)
                    .map(h -> Map.<String, Object>of(
                        "type", "result",
                        "rank", h.rank(),
                        "file", h.document().displayPath(),
                        "title", h.document().title(),
                        "score", h.score(),
                        "rrfScore", h.rrfScore(),
                        "rerankScore", h.rerankScore(),
                        "snippet", h.snippet() != null ? h.snippet() : ""
                    ));

                // 最后推送完成消息
                var completeMsg = Map.<String, Object>of(
                    "type", "complete",
                    "count", results.size(),
                    "took_ms", tookMs
                );

                return resultFlux.concatWith(Flux.just(completeMsg));
            } catch (Exception e) {
                log.error("Search failed: {}", e.getMessage());
                return Flux.just(Map.<String, Object>of(
                    "type", "error",
                    "message", e.getMessage()
                ));
            }
        });
    }
}
