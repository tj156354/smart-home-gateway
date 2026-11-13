package com.smarthome.config;

import com.smarthome.security.WebSocketAuthInterceptor;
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
    private final WebSocketAuthInterceptor authInterceptor;

    public WebSocketConfig(DeviceStateHandler deviceStateHandler, WebSocketAuthInterceptor authInterceptor) {
        this.deviceStateHandler = deviceStateHandler;
        this.authInterceptor = authInterceptor;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(deviceStateHandler, "/ws/devices")
                .addInterceptors(authInterceptor)
                .setAllowedOriginPatterns("*");
    }
}
