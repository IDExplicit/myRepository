package com.aifitcoach.backend.error;

/** AI 服务超时，对外映射成 504 ai_service_timeout */
public class AiServiceTimeoutException extends RuntimeException {

    public AiServiceTimeoutException() {
        super("AI 服务超时，请稍后重试");
    }
}
