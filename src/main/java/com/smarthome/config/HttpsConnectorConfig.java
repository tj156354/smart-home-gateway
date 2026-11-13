package com.smarthome.config;

import org.apache.catalina.connector.Connector;
import org.apache.tomcat.util.net.SSLHostConfig;
import org.apache.tomcat.util.net.SSLHostConfigCertificate;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 附加 HTTPS 连接器（固定域名直连入口）。keystore 缺失时不启用，主 8090 HTTP 不受影响。
 */
@Configuration
public class HttpsConnectorConfig {

    private final IngressProperties ingress;

    public HttpsConnectorConfig(IngressProperties ingress) {
        this.ingress = ingress;
    }

    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> httpsConnectorCustomizer() {
        return factory -> {
            if (!ingress.tlsConfigured() || !Files.exists(Path.of(ingress.getKeystore()))) {
                return;
            }
            Connector connector = new Connector(TomcatServletWebServerFactory.DEFAULT_PROTOCOL);
            connector.setPort(ingress.getTlsPort());
            connector.setScheme("https");
            connector.setSecure(true);
            if (connector.getProtocolHandler() instanceof org.apache.coyote.http11.Http11NioProtocol protocol) {
                protocol.setSSLEnabled(true);
            }
            SSLHostConfig ssl = new SSLHostConfig();
            SSLHostConfigCertificate cert = new SSLHostConfigCertificate(ssl, SSLHostConfigCertificate.Type.UNDEFINED);
            cert.setCertificateKeystoreFile(ingress.getKeystore());
            cert.setCertificateKeystorePassword(ingress.getKeystorePassword());
            cert.setCertificateKeystoreType("PKCS12");
            ssl.addCertificate(cert);
            connector.addSslHostConfig(ssl);
            factory.addAdditionalTomcatConnectors(connector);
        };
    }
}
