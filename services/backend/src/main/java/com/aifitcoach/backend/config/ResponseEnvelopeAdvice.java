package com.aifitcoach.backend.config;

import com.aifitcoach.backend.dto.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.AbstractJackson2HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

/**
 * 给控制器返回的数据套上统一外壳 {code, message, data, requestId}，控制器只管返回自己的数据。
 * 只处理 /api/ 下、由 Jackson 写出的 JSON 响应，其余原样返回：/healthz 和文档接口不在 /api/ 下；
 * SSE 是直接写响应流的，不经过消息转换器；204 的空响应 body 是 null。
 */
@RestControllerAdvice(basePackages = "com.aifitcoach.backend.controller")
public class ResponseEnvelopeAdvice implements ResponseBodyAdvice<Object> {

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        // 要不要套外壳取决于请求路径和最终的内容类型，这两样到 beforeBodyWrite 才知道，所以那里统一判断
        return true;
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType selectedContentType,
                                  Class<? extends HttpMessageConverter<?>> converterType,
                                  ServerHttpRequest request, ServerHttpResponse response) {
        if (body == null || body instanceof ApiResponse || body instanceof String || !isUnderApi(request)) {
            return body;
        }
        // 只包由 Jackson 写出的 JSON：返回的 ApiResponse 正好交给同一个转换器去写，类型不会对不上
        if (!AbstractJackson2HttpMessageConverter.class.isAssignableFrom(converterType)
                || selectedContentType == null
                || !selectedContentType.isCompatibleWith(MediaType.APPLICATION_JSON)) {
            return body;
        }
        return ApiResponse.ok(body, RequestContext.requestId());
    }

    private static boolean isUnderApi(ServerHttpRequest request) {
        HttpServletRequest servletRequest = ((ServletServerHttpRequest) request).getServletRequest();
        String path = servletRequest.getRequestURI().substring(servletRequest.getContextPath().length());
        return path.startsWith("/api/");
    }
}
