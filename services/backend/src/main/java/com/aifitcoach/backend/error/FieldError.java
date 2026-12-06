package com.aifitcoach.backend.error;

/**
 * 字段级错误明细。按接口约定只有 code=validation_error 的响应带 details。
 */
public record FieldError(String field, String message) {
}
