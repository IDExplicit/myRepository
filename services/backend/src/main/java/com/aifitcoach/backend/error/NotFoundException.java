package com.aifitcoach.backend.error;

/**
 * 404 not_found：资源不存在或不属于当前用户。
 * 访问别人的数据也报 404，不泄露"这条数据存在"这件事。
 */
public class NotFoundException extends ApiException {

    public NotFoundException() {
        super("not_found", 404, "资源不存在");
    }

    public NotFoundException(String message) {
        super("not_found", 404, message);
    }
}
