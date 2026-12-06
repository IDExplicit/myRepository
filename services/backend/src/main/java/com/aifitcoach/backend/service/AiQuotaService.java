package com.aifitcoach.backend.service;

import com.aifitcoach.backend.config.AppProperties;
import com.aifitcoach.backend.error.RateLimitedException;
import org.springframework.stereotype.Service;

/**
 * 每日 AI 调用限额：每个用户每天最多调用 AI 服务 app.ai.daily-limit 次（0 表示不限），见 app-api.md「每日限额」。
 * 按请求计数而不是按 token：调用之前就知道这一次算不算超额，不用等 AI 服务返回用量。
 * 计数存在哪由 app.auth.refresh-token-store 决定（和 refreshToken 共用），见 AuthStoreConfig。
 */
@Service
public class AiQuotaService {

    private final DailyQuotaStore store;
    private final AppProperties props;

    public AiQuotaService(DailyQuotaStore store, AppProperties props) {
        this.store = store;
        this.props = props;
        // 负数多半是配置写错了（比如把「不限」写成 -1），按不限处理会悄悄关掉限额，所以启动时就拦下
        if (props.getAi().getDailyLimit() < 0) {
            throw new IllegalStateException("app.ai.daily-limit（环境变量 APP_AI_DAILY_LIMIT）不能是负数，0 表示不限，当前值："
                    + props.getAi().getDailyLimit());
        }
    }

    /**
     * 扣一次额度，超过限额抛 RateLimitedException（429）。
     * 调用 AI 服务的接口在「参数校验、归属校验都通过之后，调用 AI 服务之前」调它：更早失败的请求不该占用用户的额度。
     * 先加再判断：超过限额的那一次也计数，AI 服务最后成功与否不影响——每次请求就是一次调用。
     */
    public void consume(Long userId) {
        int limit = props.getAi().getDailyLimit();
        // 0 表示不限，这时不去动计数（负数在构造时已经被拦下）
        if (limit == 0) {
            return;
        }
        if (store.increment(userId) > limit) {
            throw new RateLimitedException(limit);
        }
    }
}
