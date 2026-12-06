package com.aifitcoach.backend.error;

/**
 * 401 invalid_refresh_token：refreshToken 已过期、已经被用过（轮换）或者已经登出。只出现在 POST /auth/refresh。
 * 和 unauthorized 用不同的码：客户端看到它就知道该重新登录，而不是再去刷新
 */
public class InvalidRefreshTokenException extends ApiException {

    public InvalidRefreshTokenException() {
        super("invalid_refresh_token", 401, "刷新令牌无效，请重新登录");
    }
}
