package dev.mini.qmd.server.websocket;

import dev.mini.qmd.search.HybridSearch;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.reactive.HandlerMapping;
import org.springframework.web.reactive.handler.SimpleUrlHandlerMapping;
import org.springframework.web.reactive.socket.server.support.WebSocketHandlerAdapter;

import java.util.Map;

/**
 * WebSocket 配置 — 注册流式搜索端点。
 * <p>
 * 端点：{@code ws://localhost:8182/ws/search}
 */
@Configuration
public class WebSocketConfig {

    @Autowired(required = false)
    private HybridSearch hybridSearch;

    @Bean
    public HandlerMapping webSocketHandlerMapping() {
        var handler = new SearchWebSocketHandler(hybridSearch);
        var map = Map.of("/ws/search", handler);
        var mapping = new SimpleUrlHandlerMapping();
        mapping.setUrlMap(map);
        mapping.setOrder(-1); // 优先于 REST 端点
        return mapping;
    }

    @Bean
    public WebSocketHandlerAdapter webSocketHandlerAdapter() {
        return new WebSocketHandlerAdapter();
    }
}
