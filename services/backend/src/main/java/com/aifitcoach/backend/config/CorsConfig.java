package com.aifitcoach.backend.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;

import java.util.List;

/**
 * CORS 只在 local profile 打开（app.cors.enabled=true），生产环境走同源小程序不需要。
 */
@Configuration
public class CorsConfig {

    @Bean
    @ConditionalOnProperty(prefix = "app.cors", name = "enabled", havingValue = "true")
    public CorsFilter corsFilter() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOriginPatterns(List.of("*"));
        config.setAllowedMethods(List.of("*"));
        // Cache-Control：H5 的流式对话请求会带 Cache-Control: no-cache。放行列表里少了它，浏览器的预检就会失败，
        // 页面上看到的是「网络异常」（2026-12-05 联调时踩到）
        config.setAllowedHeaders(List.of("Authorization", "Content-Type", "X-Request-Id", "Cache-Control", "Accept"));
        config.setExposedHeaders(List.of("X-Request-Id"));
        config.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return new CorsFilter(source);
    }
}
