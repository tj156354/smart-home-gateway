package com.smarthome.websocket;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarthome.model.DeviceState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * WebSocket处理器 - 向前端实时推送设备状态变化
 */
@Component
public class DeviceStateHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(DeviceStateHandler.class);

    private final CopyOnWriteArraySet<WebSocketSession> sessions = new CopyOnWriteArraySet<>();
    private final ObjectMapper objectMapper;

    public DeviceStateHandler(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        sessions.add(session);
        log.info("WebSocket客户端连接: {}, 当前连接数: {}", session.getId(), sessions.size());
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        sessions.remove(session);
        log.info("WebSocket客户端断开: {}, 当前连接数: {}", session.getId(), sessions.size());
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        // 可用于接收前端发来的心跳或订阅请求
        log.debug("收到WebSocket消息: {}", message.getPayload());
    }

    /**
     * 向所有连接的客户端广播设备状态变化
     */
    public void broadcastDeviceState(Long deviceId, String deviceName, DeviceState state) {
        try {
            Map<String, Object> payload = Map.of(
                    "type", "device_state",
                    "deviceId", deviceId,
                    "deviceName", deviceName,
                    "state", state,
                    "timestamp", System.currentTimeMillis()
            );
            String json = objectMapper.writeValueAsString(payload);
            TextMessage textMessage = new TextMessage(json);

            for (WebSocketSession session : sessions) {
                if (session.isOpen()) {
                    try {
                        session.sendMessage(textMessage);
                    } catch (IOException e) {
                        log.error("推送WebSocket消息失败: session={}", session.getId(), e);
                    }
                }
            }
        } catch (Exception e) {
            log.error("构建WebSocket消息失败: {}", e.getMessage(), e);
        }
    }
}
