package com.aifitcoach.backend.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/**
 * 每个请求都带 X-Request-Id：客户端带来了就沿用，没带就生成；
 * 响应头原样回传，同时放进请求上下文和 MDC（日志模板里输出），业务后端调 AI 服务时也用同一个 ID。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestIdFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String incoming = request.getHeader("X-Request-Id");
        String requestId = incoming == null || incoming.isBlank()
                ? UUID.randomUUID().toString().replace("-", "")
                : incoming.trim();
        if (requestId.length() > 64) {
            // 上游传来的 ID 不可信，截断避免撑爆日志和存储
            requestId = requestId.substring(0, 64);
        }

        RequestContext.Context ctx = new RequestContext.Context();
        ctx.setRequestId(requestId);
        RequestContext.set(ctx);
        MDC.put("requestId", requestId);
        response.setHeader("X-Request-Id", requestId);
        try {
            chain.doFilter(request, response);
        } finally {
            RequestContext.clear();
            MDC.remove("requestId");
        }
    }
}
