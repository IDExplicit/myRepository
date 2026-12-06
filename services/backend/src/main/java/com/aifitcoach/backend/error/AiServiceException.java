package com.aifitcoach.backend.error;

/**
 * AI 服务返回错误（或连不上）。对外统一映射成 502 ai_service_error。
 * upstreamCode 保留 AI 服务侧的原始 code，方便排查。
 */
public class AiServiceException extends RuntimeException {

    private final String upstreamCode;

    public AiServiceException(String message, String upstreamCode) {
        super(message);
        this.upstreamCode = upstreamCode;
    }

    public String getUpstreamCode() {
        return upstreamCode;
    }
}
