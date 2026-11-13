package com.smarthome.websocket;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarthome.model.DeviceState;
import com.smarthome.model.HaEntity;
import com.smarthome.model.PermissionTarget;
import com.smarthome.service.PermissionService;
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
    private final PermissionService permissions;

    public DeviceStateHandler(ObjectMapper objectMapper, PermissionService permissions) {
        this.objectMapper = objectMapper;
        this.permissions = permissions;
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
     * 向所有已认证客户端广播设备状态变化。
     */
    public void broadcastDeviceState(Long deviceId, String deviceName, DeviceState state) {
        broadcast("device_state", Map.of(
                "deviceId", deviceId,
                "deviceName", deviceName,
                "state", state
        ));
    }

    public void broadcast(String type, Object data) {
        try {
            Map<String, Object> payload = Map.of(
                    "type", type,
                    "data", data,
                    "timestamp", System.currentTimeMillis()
            );
            TextMessage textMessage = new TextMessage(objectMapper.writeValueAsString(payload));
            for (WebSocketSession session : sessions) {
                if (!session.isOpen() || !canReceive(session, type, data)) continue;
                try {
                    synchronized (session) {
                        session.sendMessage(textMessage);
                    }
                } catch (IOException e) {
                    sessions.remove(session);
                    log.warn("推送WebSocket消息失败: session={}", session.getId());
                }
            }
        } catch (Exception e) {
            log.error("构建WebSocket消息失败: {}", e.getMessage(), e);
        }
    }

    private boolean canReceive(WebSocketSession session, String type, Object data) {
        Object value = session.getAttributes().get("username");
        if (!(value instanceof String username)) return false;
        try {
            if ("ha_state".equals(type) && data instanceof HaEntity entity) {
                return permissions.canView(username, PermissionTarget.ENTITY, entity.getEntityId());
            }
            if ("automation_execution".equals(type) || "notification".equals(type)) {
                return permissions.canView(username, PermissionTarget.PAGE, "automation");
            }
            if ("alert".equals(type)) return true;
            return permissions.isElevated(username);
        } catch (RuntimeException ex) {
            return false;
        }
    }
}
