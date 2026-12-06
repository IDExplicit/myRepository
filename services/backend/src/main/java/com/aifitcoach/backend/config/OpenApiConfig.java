package com.aifitcoach.backend.config;

import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.Map;
import java.util.Set;

/**
 * 让 OpenAPI 文档和实际响应一致：/api/ 下的接口返回的是统一外壳（见 ResponseEnvelopeAdvice），
 * 控制器的方法签名上只有 data 的类型，所以文档里把 2xx 响应的 schema 包一层。
 * /healthz 不带外壳，springdoc 的 OperationCustomizer 只给得出接口方法、给不出路径，
 * 所以回头到 handler mapping 里查这个方法挂在哪些路径上。
 */
@Configuration
public class OpenApiConfig {

    @Bean
    public OperationCustomizer responseEnvelopeCustomizer(ObjectProvider<RequestMappingHandlerMapping> handlerMappings) {
        return (operation, handlerMethod) -> {
            if (servesApiPath(handlerMethod, handlerMappings.getObject())) {
                wrapSuccessSchemas(operation.getResponses());
            }
            return operation;
        };
    }

    private static boolean servesApiPath(HandlerMethod handlerMethod, RequestMappingHandlerMapping mappings) {
        for (Map.Entry<RequestMappingInfo, HandlerMethod> entry : mappings.getHandlerMethods().entrySet()) {
            if (entry.getValue().equals(handlerMethod)) {
                RequestMappingInfo info = entry.getKey();
                // Spring 6 默认用 PathPattern 解析路径；AntPathMatcher 那套保留兼容，所以两边都看一下
                Set<String> paths = info.getPathPatternsCondition() != null
                        ? info.getPathPatternsCondition().getPatternValues()
                        : info.getPatternsCondition().getPatterns();
                if (paths.stream().anyMatch(path -> path.startsWith("/api/"))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void wrapSuccessSchemas(ApiResponses responses) {
        responses.forEach((status, response) -> {
            // 204 没有内容（content 为 null），自然跳过
            if (status.length() == 3 && status.charAt(0) == '2' && response.getContent() != null) {
                response.getContent().values().forEach(mediaType -> {
                    if (mediaType.getSchema() != null) {
                        mediaType.setSchema(envelopeOf(mediaType.getSchema()));
                    }
                });
            }
        });
    }

    private static Schema<?> envelopeOf(Schema<?> data) {
        // data 原样放进外壳：它通常是个 $ref（指向 components 里的 DTO），不去动它
        return new ObjectSchema()
                .addProperty("code", stringSchema("成功时固定是 ok"))
                .addProperty("message", stringSchema("成功时固定是 ok"))
                .addProperty("data", data)
                .addProperty("requestId", stringSchema("和响应头 X-Request-Id 相同"))
                .addRequiredItem("code").addRequiredItem("message").addRequiredItem("data").addRequiredItem("requestId");
    }

    private static StringSchema stringSchema(String description) {
        StringSchema schema = new StringSchema();
        schema.setDescription(description);
        return schema;
    }
}
