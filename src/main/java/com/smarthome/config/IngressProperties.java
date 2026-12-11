package com.smarthome.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 外网入口自愈配置：固定域名直连（dynv6 + Let's Encrypt）与 Funnel 兜底入口的双向切换参数。
 * 全部走环境变量注入，服务端改 compose 即可调整，无需重发 APK。
 */
@Component
public class IngressProperties {

    @Value("${ingress.direct-url:}")
    private String directUrl;

    @Value("${ingress.lan-url:}")
    private String lanUrl;

    @Value("${ingress.funnel-base:}")
    private String funnelBase;

    @Value("${ingress.funnel-host-suffix:.ts.net}")
    private String funnelHostSuffix;

    @Value("${ingress.redirect-enabled:true}")
    private boolean redirectEnabled;

    @Value("${ingress.health-ifaces:enp2s0,wlp3s0}")
    private List<String> healthIfaces;

    @Value("${ingress.tls.port:8443}")
    private int tlsPort;

    @Value("${ingress.tls.keystore:}")
    private String keystore;

    @Value("${ingress.tls.keystore-password:}")
    private String keystorePassword;

    public String getDirectUrl() {
        return directUrl;
    }

    public String getLanUrl() {
        return lanUrl;
    }

    public String getFunnelBase() {
        return funnelBase;
    }

    public String getFunnelHostSuffix() {
        return funnelHostSuffix;
    }

    public boolean isRedirectEnabled() {
        return redirectEnabled;
    }

    public List<String> getHealthIfaces() {
        return healthIfaces;
    }

    public int getTlsPort() {
        return tlsPort;
    }

    public String getKeystore() {
        return keystore;
    }

    public String getKeystorePassword() {
        return keystorePassword;
    }

    public boolean tlsConfigured() {
        return keystore != null && !keystore.isBlank() && keystorePassword != null && !keystorePassword.isBlank();
    }
}
