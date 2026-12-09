package com.smarthome.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarthome.config.IngressProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.FileInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.Date;
import java.util.Enumeration;

/**
 * 直连路径健康门控：证书有效 且 公网 DoH 解析到的 AAAA 等于本机当前稳定 GUA 时才允许 302 切直连。
 * 防止 PD 前缀轮换后 DDNS 陈旧窗口期（最长一个上报周期）把用户 302 到死地址。
 */
@Service
public class IngressHealthService {

    private static final Logger log = LoggerFactory.getLogger(IngressHealthService.class);

    private final IngressProperties ingress;
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private volatile boolean directHealthy = false;

    public IngressHealthService(IngressProperties ingress) {
        this.ingress = ingress;
    }

    @Scheduled(initialDelay = 5000, fixedDelay = 60000)
    public void refresh() {
        boolean healthy = false;
        try {
            healthy = ingress.isRedirectEnabled() && ingress.tlsConfigured()
                    && certValid() && portOpen() && dnsMatches();
        } catch (Exception e) {
            log.debug("ingress health check failed: {}", e.toString());
        }
        if (healthy != directHealthy) {
            log.info("ingress direct-path healthy: {} -> {}", directHealthy, healthy);
        }
        directHealthy = healthy;
    }

    public boolean isDirectHealthy() {
        return directHealthy;
    }

    /** 证书续期落地后容器未重启时 8443 连接器不在，禁止 302 把用户送到死端口 */
    private boolean portOpen() {
        try (java.net.Socket s = new java.net.Socket()) {
            s.connect(new java.net.InetSocketAddress("127.0.0.1", ingress.getTlsPort()), 1000);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private boolean certValid() {
        try (FileInputStream in = new FileInputStream(ingress.getKeystore())) {
            KeyStore ks = KeyStore.getInstance("PKCS12");
            ks.load(in, ingress.getKeystorePassword().toCharArray());
            Date now = new Date();
            Enumeration<String> aliases = ks.aliases();
            while (aliases.hasMoreElements()) {
                if (ks.getCertificate(aliases.nextElement()) instanceof X509Certificate c
                        && !c.getNotAfter().before(now) && !c.getNotBefore().after(now)) {
                    return true;
                }
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    private boolean dnsMatches() throws Exception {
        if (ingress.getDirectUrl() == null || ingress.getDirectUrl().isBlank()) {
            return false;
        }
        String current = currentStableV6();
        if (current == null) {
            return false;
        }
        String host = URI.create(ingress.getDirectUrl()).getHost();
        HttpRequest req = HttpRequest.newBuilder(URI.create("https://dns.alidns.com/resolve?name=" + host + "&type=AAAA"))
                .header("Accept", "application/dns-json")
                .timeout(Duration.ofSeconds(8))
                .GET()
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) {
            return false;
        }
        JsonNode answers = json.readTree(resp.body()).path("Answer");
        if (!answers.isArray()) {
            return false;
        }
        for (JsonNode a : answers) {
            if (a.path("type").asInt() == 28 && current.equalsIgnoreCase(a.path("data").asText().trim())) {
                return true;
            }
        }
        return false;
    }

    private String currentStableV6() {
        // 容器最小镜像无 bash/ip：直接读 /proc/net/if_inet6（flags: 0x01 temporary / 0x20 deprecated / 0x40 tentative）
        // 口径与 ddns-dynv6.sh 一致：优先 IID 含 fffe 的稳定 EUI-64 地址
        try {
            java.util.List<String> lines =
                    java.nio.file.Files.readAllLines(java.nio.file.Path.of("/proc/net/if_inet6"), StandardCharsets.US_ASCII);
            String fallback = null;
            for (String iface : ingress.getHealthIfaces()) {
                for (String line : lines) {
                    String[] f = line.trim().split("\\s+");
                    // 列序：addr prefixlen scope flags ifname
                    if (f.length < 6) {
                        continue;
                    }
                    String hex = f[0];
                    int scope = Integer.parseInt(f[3], 16);
                    int flags = Integer.parseInt(f[4], 16);
                    if (!f[5].equals(iface) || scope != 0) {
                        continue;
                    }
                    if ((flags & 0x01) != 0 || (flags & 0x20) != 0 || (flags & 0x40) != 0) {
                        continue;
                    }
                    byte[] bytes = new byte[16];
                    for (int i = 0; i < 16; i++) {
                        bytes[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
                    }
                    String formatted = java.net.InetAddress.getByAddress(bytes).getHostAddress();
                    if (hex.substring(16).contains("fffe")) {
                        return formatted;
                    }
                    if (fallback == null) {
                        fallback = formatted;
                    }
                }
            }
            return fallback;
        } catch (Exception e) {
            return null;
        }
    }
}
