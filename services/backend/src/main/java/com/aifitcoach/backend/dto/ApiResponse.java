package com.aifitcoach.backend.dto;

import com.aifitcoach.backend.error.FieldError;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * /api/ 下所有 JSON 响应共用的外壳，成功和失败是同一个结构（见 app-api.md「通用约定」）：
 * 成功时接口自己的数据在 data 里，失败时 data 是 null、code 和 message 说明原因。
 * details 只有 validation_error 带；其余情况不输出这个字段，客户端不用区分「没有」和「空数组」。
 */
public record ApiResponse<T>(String code, String message, T data, String requestId,
                             @JsonInclude(JsonInclude.Include.NON_EMPTY) List<FieldError> details) {

    public static <T> ApiResponse<T> ok(T data, String requestId) {
        return new ApiResponse<>("ok", "ok", data, requestId, null);
    }

    /** 失败：code、message 取自错误码表，details 只在 validation_error 时传 */
    public static ApiResponse<Void> error(String code, String message, String requestId, List<FieldError> details) {
        return new ApiResponse<>(code, message, null, requestId, details);
    }
}
