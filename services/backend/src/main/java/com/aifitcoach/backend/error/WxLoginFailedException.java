package com.aifitcoach.backend.error;

/** 401 wx_login_failed：微信登录失败（code 无效或过期） */
public class WxLoginFailedException extends ApiException {

    public WxLoginFailedException(String message) {
        super("wx_login_failed", 401, message);
    }
}
