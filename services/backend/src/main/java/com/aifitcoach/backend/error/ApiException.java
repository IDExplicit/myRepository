package com.aifitcoach.backend.error;

import java.util.List;

/**
 * 带错误码的业务异常：HTTP 状态、code、message 一起决定，见 app-api.md 的错误码表。
 */
public class ApiException extends RuntimeException {

    private final String code;
    private final int status;
    private final List<FieldError> details;

    public ApiException(String code, int status, String message) {
        this(code, status, message, null);
    }

    public ApiException(String code, int status, String message, List<FieldError> details) {
        super(message);
        this.code = code;
        this.status = status;
        this.details = details;
    }

    public String getCode() {
        return code;
    }

    public int getStatus() {
        return status;
    }

    public List<FieldError> getDetails() {
        return details;
    }
}
