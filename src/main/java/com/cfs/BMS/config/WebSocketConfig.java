package com.cfs.BMS.config;

import com.cfs.BMS.websocket.SeatHoldWebSocketHandler;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

@Configuration
@EnableWebSocket
@RequiredArgsConstructor
public class WebSocketConfig implements WebSocketConfigurer {

    private final SeatHoldWebSocketHandler seatHoldWebSocketHandler;

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(seatHoldWebSocketHandler, "/api/ws/seats", "/api/v1/ws/seats")
                .setAllowedOriginPatterns("*");
    }
}
