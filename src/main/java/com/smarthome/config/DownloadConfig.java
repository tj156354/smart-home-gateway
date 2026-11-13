package com.smarthome.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * APK 更新包分发：把容器外的安装包共享目录原样挂到 /download/ 下，
 * 与网页同源，局域网与外网 /app/ 子路径都能直接下载，避免跨域。
 */
@Configuration
public class DownloadConfig implements WebMvcConfigurer {
    private final String directory;

    public DownloadConfig(@Value("${app-download.directory:/app/apk}") String directory) {
        this.directory = directory;
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        String location = directory.endsWith("/") ? directory : directory + "/";
        registry.addResourceHandler("/download/**").addResourceLocations("file:" + location);
    }
}
