package com.aifitcoach.backend.service;

import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;

/**
 * 把每日限额的计数存在 Redis 里：服务器上的实现，后端重启、多实例都不受影响。
 * key 是 aifit:quota:<userId>:<yyyyMMdd>，当天的第一次计数时设 36 小时过期，之后由 Redis 自己回收。
 * Redis 连不上时异常直接抛出去，由 GlobalExceptionHandler 兜底成 500，不悄悄放行：
 * 限额是用来控制模型调用开销的，计数没记上就不能当这次调用没发生过（和 RedisSessionStore 是同一个取舍）。
 */
public class RedisDailyQuotaStore implements DailyQuotaStore {

    private static final String KEY_PREFIX = "aifit:quota:";
    /** 比一天长就够：key 里带着日期，过了当天就再也不会被读，留着只是等 Redis 回收 */
    private static final Duration TTL = Duration.ofHours(36);

    private final StringRedisTemplate redis;

    public RedisDailyQuotaStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public long increment(long userId) {
        String key = KEY_PREFIX + userId + ":" + DailyQuotaStore.today();
        // INCR 是原子操作：同一个用户并发请求也不会少记
        Long count = redis.opsForValue().increment(key);
        if (count == null) {
            // 只有在 pipeline / 事务里执行时 INCR 才拿不到结果，这里不会在那种上下文里调；真出现了也不能当成 0 放行
            throw new IllegalStateException("Redis INCR 没有返回计数：" + key);
        }
        // 只在当天的第一次（结果为 1）设过期时间：每次都设的话，一直在用的用户 key 永远不过期
        if (count == 1L) {
            redis.expire(key, TTL);
        }
        return count;
    }
}
