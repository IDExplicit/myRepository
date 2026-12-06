package com.aifitcoach.backend.config;

/**
 * 从请求头 Authorization: Bearer <token> 里取 token（拦截器用）。
 * 登录、刷新、登出三个接口不带 Authorization，它们要的 refreshToken 在请求体里。
 */
public final class BearerTokens {

    private BearerTokens() {
    }

    /** 格式不对（没带头、不是 Bearer、token 为空）返回 null */
    public static String extract(String authorizationHeader) {
        if (authorizationHeader == null || !authorizationHeader.startsWith("Bearer ")) {
            return null;
        }
        String token = authorizationHeader.substring("Bearer ".length()).trim();
        return token.isEmpty() ? null : token;
    }
}
