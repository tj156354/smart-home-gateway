package com.smarthome.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class HaWebSocketService implements WebSocket.Listener {
    private static final Logger log = LoggerFactory.getLogger(HaWebSocketService.class);
    private final HaApiClient api;
    private final HaSyncService sync;
    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newHttpClient();
    private final StringBuilder messageBuffer = new StringBuilder();
    private final AtomicBoolean connecting = new AtomicBoolean();
    private volatile WebSocket socket;
    private volatile boolean authenticated;

    public HaWebSocketService(HaApiClient api, HaSyncService sync, ObjectMapper mapper) {
        this.api = api;
        this.sync = sync;
        this.mapper = mapper;
    }

    @Scheduled(initialDelay = 3000, fixedDelay = 15000)
    public void ensureConnected() {
        if (!api.isConfigured() || authenticated || !connecting.compareAndSet(false, true)) return;
        http.newWebSocketBuilder().buildAsync(URI.create(api.websocketUrl()), this)
                .whenComplete((ws, error) -> {
                    connecting.set(false);
                    if (error != null) log.warn("HA WebSocket 连接失败: {}", error.getMessage());
                    else socket = ws;
                });
    }

    @Override
    public void onOpen(WebSocket webSocket) {
        socket = webSocket;
        webSocket.request(1);
    }

    @Override
    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
        synchronized (messageBuffer) {
            messageBuffer.append(data);
            if (last) {
                handle(messageBuffer.toString());
                messageBuffer.setLength(0);
            }
        }
        webSocket.request(1);
        return null;
    }

    private void handle(String text) {
        try {
            JsonNode node = mapper.readTree(text);
            String type = node.path("type").asText();
            if ("auth_required".equals(type)) {
                send(Map.of("type", "auth", "access_token", api.token()));
            } else if ("auth_ok".equals(type)) {
                authenticated = true;
                send(Map.of("id", 2, "type", "config/device_registry/list"));
                send(Map.of("id", 3, "type", "config/entity_registry/list"));
                send(Map.of("id", 4, "type", "config/area_registry/list"));
                send(Map.of("id", 5, "type", "subscribe_events", "event_type", "state_changed"));
                sync.fullSync();
                log.info("HA WebSocket 已连接");
            } else if ("result".equals(type) && node.path("success").asBoolean()) {
                int id = node.path("id").asInt();
                if (id == 2) sync.syncDeviceRegistry(node.path("result"));
                if (id == 3) sync.syncEntityRegistry(node.path("result"));
                if (id == 4) sync.syncAreaRegistry(node.path("result"));
            } else if ("event".equals(type) && node.path("id").asInt() == 5) {
                JsonNode newState = node.path("event").path("data").path("new_state");
                if (!newState.isMissingNode() && !newState.isNull()) sync.updateState(newState, true);
            } else if ("auth_invalid".equals(type)) {
                log.error("HA_TOKEN 无效，WebSocket 认证失败");
                authenticated = false;
            }
        } catch (Exception ex) {
            log.warn("处理 HA WebSocket 消息失败: {}", ex.getMessage());
        }
    }

    private void send(Object message) throws Exception {
        WebSocket current = socket;
        if (current != null) current.sendText(mapper.writeValueAsString(message), true);
    }

    @Override
    public void onError(WebSocket webSocket, Throwable error) {
        authenticated = false;
        socket = null;
        log.warn("HA WebSocket 异常: {}", error.getMessage());
    }

    @Override
    public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
        authenticated = false;
        socket = null;
        return WebSocket.Listener.super.onClose(webSocket, statusCode, reason);
    }

    @PreDestroy
    public void close() {
        if (socket != null) socket.sendClose(WebSocket.NORMAL_CLOSURE, "shutdown");
    }

    public boolean isConnected() { return authenticated; }
}
