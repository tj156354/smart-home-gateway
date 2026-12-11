package com.smarthome.controller;

import com.smarthome.config.IngressProperties;
import com.smarthome.service.IngressHealthService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 入口配置下发：前端兜底脚本据此在直连域失效时回跳 Funnel，服务端可改无需动 APK。
 */
@RestController
@RequestMapping("/api/public")
public class PublicIngressController {

    private final IngressProperties ingress;
    private final IngressHealthService health;

    public PublicIngressController(IngressProperties ingress, IngressHealthService health) {
        this.ingress = ingress;
        this.health = health;
    }

    @GetMapping("/ingress")
    public Map<String, Object> ingress() {
        return Map.of(
                "directUrl", ingress.getDirectUrl() == null ? "" : ingress.getDirectUrl(),
                "lanUrl", ingress.getLanUrl() == null ? "" : ingress.getLanUrl(),
                "funnelBase", ingress.getFunnelBase() == null ? "" : ingress.getFunnelBase(),
                "funnelPrefix", "/app",
                "directHealthy", health.isDirectHealthy());
    }
}
