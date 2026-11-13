package com.smarthome.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * WAN 子路径兼容过滤器。
 * 外网经 Tailscale Funnel 的 /app/ 子路径访问时（若代理未剥离前缀），
 * 这里剥掉 /app 前缀恢复根路径语义；局域网根路径访问完全不受影响。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class SubPathStripFilter extends OncePerRequestFilter {

    private static final String PREFIX = "/app";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String uri = request.getRequestURI();
        if (uri.startsWith(PREFIX + "/")) {
            String stripped = uri.substring(PREFIX.length());
            chain.doFilter(new PrefixStrippedRequest(request, stripped.isEmpty() ? "/" : stripped), response);
            return;
        }
        if (uri.equals(PREFIX)) {
            response.sendRedirect(PREFIX + "/");
            return;
        }
        chain.doFilter(request, response);
    }

    private static final class PrefixStrippedRequest extends HttpServletRequestWrapper {
        private final String uri;

        PrefixStrippedRequest(HttpServletRequest request, String uri) {
            super(request);
            this.uri = uri;
        }

        @Override
        public String getRequestURI() {
            return uri;
        }

        @Override
        public String getServletPath() {
            return uri;
        }

        @Override
        public StringBuffer getRequestURL() {
            StringBuffer url = super.getRequestURL();
            int index = url.indexOf(PREFIX + "/");
            if (index >= 0) {
                url.delete(index, index + PREFIX.length());
            }
            return url;
        }
    }
}
