package com.smarthome.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HaApiClientTest {
    @Test
    void cameraImageForwardsServerSideBearerToken() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> authorization = new AtomicReference<>();
        byte[] image = "camera-image".getBytes(StandardCharsets.UTF_8);
        server.createContext("/api/camera_proxy/camera.front", exchange -> {
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            exchange.getResponseHeaders().set("Content-Type", "image/webp");
            exchange.sendResponseHeaders(200, image.length);
            exchange.getResponseBody().write(image);
            exchange.close();
        });
        server.start();
        try {
            HaApiClient client = new HaApiClient(new ObjectMapper(),
                    "http://127.0.0.1:" + server.getAddress().getPort(), "private-ha-token");

            HaApiClient.BinaryResponse response = client.getCameraImage("camera.front");

            assertThat(authorization.get()).isEqualTo("Bearer private-ha-token");
            assertThat(response.contentType()).isEqualTo("image/webp");
            assertThat(response.body()).containsExactly(image);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void cameraImageRejectsMissingTokenBeforeNetworkRequest() {
        HaApiClient client = new HaApiClient(new ObjectMapper(), "http://127.0.0.1:1", "");

        assertThatThrownBy(() -> client.getCameraImage("camera.front"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(error -> assertThat(((ResponseStatusException) error).getStatusCode().value())
                        .isEqualTo(503));
    }
}
