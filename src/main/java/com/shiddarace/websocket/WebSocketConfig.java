package com.shiddarace.websocket;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    private final GameWebSocketHub gameWebSocketHub;

    public WebSocketConfig(GameWebSocketHub gameWebSocketHub) {
        this.gameWebSocketHub = gameWebSocketHub;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(gameWebSocketHub, "/ws")
                .setAllowedOriginPatterns("*");
    }
}
