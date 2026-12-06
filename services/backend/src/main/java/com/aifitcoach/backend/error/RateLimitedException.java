package com.aifitcoach.backend.error;

/**
 * 429 rate_limited：这个用户今天调用 AI 服务的次数已到上限（见 app-api.md「每日限额」）。
 * message 可以直接给用户看，所以带着实际配置的次数。
 */
public class RateLimitedException extends ApiException {

    public RateLimitedException(int dailyLimit) {
        super("rate_limited", 429, "今天的 AI 使用次数已到上限（" + dailyLimit + " 次），明天再来吧");
    }
}
