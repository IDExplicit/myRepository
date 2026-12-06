package com.aifitcoach.backend.service;

import com.aifitcoach.backend.config.AppProperties;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.Optional;

/**
 * 把 refreshToken 存在 Redis 里：服务器上的实现，后端重启、多实例都不受影响。
 * key 是 aifit:auth:refresh:<refreshToken>，value 是用户 ID，过期时间就是 refreshToken 的有效期。
 * Redis 连不上时异常直接抛出去，由 GlobalExceptionHandler 兜底成 500，不当作「没有这个 token」：
 * 否则一次 Redis 抖动在客户端看来就是「刷新令牌无效」，所有人被登出去重新登录。
 */
public class RedisSessionStore implements SessionStore {

    private static final String KEY_PREFIX = "aifit:auth:refresh:";

    private final StringRedisTemplate redis;
    private final Duration ttl;

    public RedisSessionStore(StringRedisTemplate redis, AppProperties props) {
        this.redis = redis;
        this.ttl = Duration.ofDays(props.getAuth().getRefreshTokenTtlDays());
    }

    @Override
    public String create(Long userId) {
        String token = SessionStore.newRefreshToken();
        redis.opsForValue().set(KEY_PREFIX + token, Long.toString(userId), ttl);
        return token;
    }

    @Override
    public Optional<Long> consume(String refreshToken) {
        // GETDEL（Redis 6.2+）：取出和删除是同一条命令。同一个 refreshToken 并发刷新两次，也只有一次能拿到
        String userId = redis.opsForValue().getAndDelete(KEY_PREFIX + refreshToken);
        if (userId == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(Long.parseLong(userId));
        } catch (NumberFormatException e) {
            // value 不是用户 ID：不该出现，出现了也按无效处理
            return Optional.empty();
        }
    }

    @Override
    public void remove(String refreshToken) {
        redis.delete(KEY_PREFIX + refreshToken);
    }
}
