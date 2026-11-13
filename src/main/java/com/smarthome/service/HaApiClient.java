package com.smarthome.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

@Service
public class HaApiClient {
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
    private final ObjectMapper mapper;
    private final String baseUrl;
    private final String token;

    public HaApiClient(ObjectMapper mapper,
                       @Value("${home-assistant.url}") String baseUrl,
                       @Value("${home-assistant.token:}") String token) {
        this.mapper = mapper;
        this.baseUrl = baseUrl.replaceAll("/+$", "");
        this.token = token;
    }

    public boolean isConfigured() {
        return token != null && !token.isBlank();
    }

    public String websocketUrl() {
        if (baseUrl.startsWith("https://")) return "wss://" + baseUrl.substring(8) + "/api/websocket";
        if (baseUrl.startsWith("http://")) return "ws://" + baseUrl.substring(7) + "/api/websocket";
        throw new IllegalStateException("HA_URL 必须以 http:// 或 https:// 开头");
    }

    public String token() {
        return token;
    }

    public JsonNode getStates() {
        return request("GET", "/api/states", null);
    }

    public JsonNode callService(String domain, String service, Map<String, Object> data) {
        try {
            return request("POST", "/api/services/" + domain + "/" + service, mapper.writeValueAsString(data));
        } catch (Exception ex) {
            if (ex instanceof ResponseStatusException response) throw response;
            throw new IllegalStateException("无法序列化 HA 控制指令", ex);
        }
    }

    public BinaryResponse getCameraImage(String entityId) {
        if (!isConfigured()) throw new ResponseStatusException(HttpStatusCode.valueOf(503), "尚未配置 HA_TOKEN");
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/api/camera_proxy/" + entityId))
                    .timeout(Duration.ofSeconds(15))
                    .header("Authorization", "Bearer " + token)
                    .GET()
                    .build();
            HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new ResponseStatusException(HttpStatusCode.valueOf(response.statusCode()), "HA 摄像头请求失败");
            }
            if (response.body().length > 10 * 1024 * 1024) {
                throw new ResponseStatusException(HttpStatusCode.valueOf(502), "摄像头图片超过 10MB 限制");
            }
            return new BinaryResponse(response.headers().firstValue("Content-Type").orElse("image/jpeg"), response.body());
        } catch (ResponseStatusException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ResponseStatusException(HttpStatusCode.valueOf(502), "无法读取摄像头图片", ex);
        }
    }

    public record BinaryResponse(String contentType, byte[] body) {}

    private JsonNode request(String method, String path, String body) {
        if (!isConfigured()) throw new ResponseStatusException(HttpStatusCode.valueOf(503), "尚未配置 HA_TOKEN");
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                    .timeout(Duration.ofSeconds(15))
                    .header("Authorization", "Bearer " + token)
                    .header("Content-Type", "application/json");
            builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
            HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new ResponseStatusException(HttpStatusCode.valueOf(response.statusCode()), "HA 请求失败");
            }
            return response.body().isBlank() ? mapper.createArrayNode() : mapper.readTree(response.body());
        } catch (ResponseStatusException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ResponseStatusException(HttpStatusCode.valueOf(502), "无法连接 Home Assistant", ex);
        }
    }
}
