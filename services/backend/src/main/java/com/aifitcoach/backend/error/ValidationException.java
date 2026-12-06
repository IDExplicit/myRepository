package com.aifitcoach.backend.error;

import java.util.List;

/** 400 validation_error：参数不合法，details 逐项说明 */
public class ValidationException extends ApiException {

    public ValidationException(String message) {
        super("validation_error", 400, message);
    }

    public ValidationException(String message, List<FieldError> details) {
        super("validation_error", 400, message, details);
    }

    /** 顶层 message 取第一条明细：只有一条错误时，客户端不解析 details 也能直接展示（见 app-api.md 的示例） */
    public ValidationException(List<FieldError> details) {
        this(details == null || details.isEmpty() ? "参数不合法" : details.get(0).message(), details);
    }
}
