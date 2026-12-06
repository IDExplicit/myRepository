package com.aifitcoach.backend.error;

/** 403 dev_login_disabled：当前环境不允许开发者登录 */
public class DevLoginDisabledException extends ApiException {

    public DevLoginDisabledException() {
        super("dev_login_disabled", 403, "当前环境不允许开发者登录");
    }
}
