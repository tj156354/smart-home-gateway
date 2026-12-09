package com.smarthome.config;

import com.smarthome.service.IngressHealthService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Funnel 入口 302：从 Funnel（Host 为 ts.net 域）进来的 HTML 导航请求，
 * 在直连路径健康时跳转到固定 https 域名同路径，把外网流量从免费中继迁到 IPv6 直连。
 * 仅跳导航请求；API/静态资源不跳，保证旧页在 Funnel 上继续可用；目标 Host 不同，天然无环。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class IngressRedirectFilter extends OncePerRequestFilter {

    private static final List<String> PASS_THROUGH_PREFIXES =
            List.of("/api/", "/assets/", "/download/", "/actuator/", "/icons/", "/ws");
    private static final Pattern STATIC_EXT =
            Pattern.compile("\\.(js|css|map|png|jpe?g|gif|svg|ico|woff2?|ttf|apk|webmanifest|json)$");

    private final IngressProperties ingress;
    private final IngressHealthService health;

    public IngressRedirectFilter(IngressProperties ingress, IngressHealthService health) {
        this.ingress = ingress;
        this.health = health;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!health.isDirectHealthy()) {
            chain.doFilter(request, response);
            return;
        }
        // 未配置直连域名时不做 302，避免空目标自跳死循环
        String directUrl = ingress.getDirectUrl();
        if (directUrl == null || directUrl.isBlank()) {
            chain.doFilter(request, response);
            return;
        }
        String host = request.getHeader("Host");
        if (host == null || !host.endsWith(ingress.getFunnelHostSuffix())) {
            chain.doFilter(request, response);
            return;
        }
        if (!"GET".equals(request.getMethod())) {
            chain.doFilter(request, response);
            return;
        }
        String uri = request.getRequestURI();
        for (String prefix : PASS_THROUGH_PREFIXES) {
            if (uri.startsWith(prefix)) {
                chain.doFilter(request, response);
                return;
            }
        }
        if (STATIC_EXT.matcher(uri).find()) {
            chain.doFilter(request, response);
            return;
        }
        String accept = request.getHeader("Accept");
        boolean navigation = uri.equals("/") || uri.endsWith(".html") || (accept != null && accept.contains("text/html"));
        if (!navigation) {
            chain.doFilter(request, response);
            return;
        }
        String query = request.getQueryString();
        response.sendRedirect(directUrl + uri + (query == null ? "" : "?" + query));
    }
}
