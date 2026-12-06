package com.aifitcoach.backend.config;

import com.aifitcoach.backend.error.UnauthorizedException;
import com.aifitcoach.backend.service.TokenService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 保护 /api/v1/**（auth 除外）：校验 Bearer 里的 accessToken，把 userId 放进请求上下文。
 * accessToken 是 JWT，只验签名和有效期，不查存储，所以这里每来一个请求都不碰数据库和 Redis。
 * 挂载范围见 WebMvcConfig。
 */
@Component
public class AuthInterceptor implements HandlerInterceptor {

    private final TokenService tokenService;

    public AuthInterceptor(TokenService tokenService) {
        this.tokenService = tokenService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String token = BearerTokens.extract(request.getHeader("Authorization"));
        Long userId = token == null ? null : tokenService.verify(token).orElse(null);
        if (userId != null) {
            RequestContext.Context ctx = RequestContext.get();
            if (ctx != null) {
                ctx.setUserId(userId);
            }
            return true;
        }
        throw new UnauthorizedException();
    }
}
