package com.aifitcoach.backend.error;

/** 401 unauthorized：没带 accessToken，或者它的签名不对、已过期。对客户端都是同一件事，所以不细分原因 */
public class UnauthorizedException extends ApiException {

    public UnauthorizedException() {
        super("unauthorized", 401, "未登录或登录已失效");
    }
}
