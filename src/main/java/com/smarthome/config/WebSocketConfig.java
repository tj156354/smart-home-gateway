package com.smarthome.config;

import com.smarthome.websocket.DeviceStateHandler;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * WebSocket配置 - 用于向前端实时推送设备状态变化
 */
@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    private final DeviceStateHandler deviceStateHandler;

    public WebSocketConfig(DeviceStateHandler deviceStateHandler) {
        this.deviceStateHandler = deviceStateHandler;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(deviceStateHandler, "/ws/devices")
                .setAllowedOrigins("*");
    }
}
