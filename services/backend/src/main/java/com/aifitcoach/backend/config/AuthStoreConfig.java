package com.aifitcoach.backend.config;

import com.aifitcoach.backend.service.DailyQuotaStore;
import com.aifitcoach.backend.service.InMemoryDailyQuotaStore;
import com.aifitcoach.backend.service.InMemorySessionStore;
import com.aifitcoach.backend.service.RedisDailyQuotaStore;
import com.aifitcoach.backend.service.RedisSessionStore;
import com.aifitcoach.backend.service.SessionStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * refreshToken 存在哪（app.auth.refresh-token-store）：memory 或 redis。
 * 每日 AI 限额的计数和 refreshToken 共用同一个存储选择，没有单独的开关：需要 Redis 的场合（多个实例、重启不清零）
 * 对两者是一样的，各配各的只会多出一个配错的组合。
 * 在这里按配置显式装配，而不是给各个实现加 @ConditionalOnProperty 再交给组件扫描：
 * 条件注解依赖配置绑定的先后，出问题时是「少了一个 bean」，不如这里一眼能看出装的是哪一个。
 */
@Configuration
public class AuthStoreConfig {

    private static final String MEMORY = "memory";
    private static final String REDIS = "redis";

    @Bean
    public SessionStore sessionStore(AppProperties props, ObjectProvider<StringRedisTemplate> redisTemplate) {
        String store = requireKnownStore(props);
        if (MEMORY.equals(store)) {
            return new InMemorySessionStore(props);
        }
        // 选 redis 时才取模板：用内存实现时不需要上下文里有 Redis
        return new RedisSessionStore(redisTemplate.getObject(), props);
    }

    /** 每日 AI 限额的计数，和上面的 refreshToken 用同一个存储选择 */
    @Bean
    public DailyQuotaStore dailyQuotaStore(AppProperties props, ObjectProvider<StringRedisTemplate> redisTemplate) {
        String store = requireKnownStore(props);
        if (MEMORY.equals(store)) {
            return new InMemoryDailyQuotaStore();
        }
        return new RedisDailyQuotaStore(redisTemplate.getObject());
    }

    /** 配置值只能是 memory 或 redis：配错了就在启动时失败，不要等到第一次登录时才发现 */
    private static String requireKnownStore(AppProperties props) {
        String store = props.getAuth().getRefreshTokenStore();
        if (MEMORY.equals(store) || REDIS.equals(store)) {
            return store;
        }
        throw new IllegalStateException("app.auth.refresh-token-store（环境变量 APP_REFRESH_TOKEN_STORE）只能是 "
                + MEMORY + " 或 " + REDIS + "，当前是「" + store + "」");
    }
}
