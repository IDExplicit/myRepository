package com.aifitcoach.backend.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 每日 AI 限额计数的 Redis 实现，不连真实的 Redis：StringRedisTemplate 和 ValueOperations 都用 Mockito 模拟，
 * 验证 key 的前缀和当天的日期、只在当天第一次计数时设过期时间，以及 Redis 出错时异常会抛出去。
 */
@ExtendWith(MockitoExtension.class)
class RedisDailyQuotaStoreTest {

    @Mock
    private StringRedisTemplate redis;
    @Mock
    private ValueOperations<String, String> values;

    @Test
    void incrementsUnderThePrefixedKeyOfTodayAndReturnsTheNewCount() {
        when(redis.opsForValue()).thenReturn(values);
        // 日期不在测试里算：只认 key 的前缀和末尾 8 位数字（yyyyMMdd），跨零点那一瞬间跑也不会错
        when(values.increment(argThat(RedisDailyQuotaStoreTest::isKeyOfUser42))).thenReturn(3L);

        assertThat(store().increment(42L)).isEqualTo(3L);

        // 不是当天的第一次：不动过期时间（每次都设的话，一直在用的用户 key 永远不过期）
        verify(redis, never()).expire(anyString(), any(Duration.class));
    }

    @Test
    void setsTheExpiryOnlyWhenTheIncrementIsTheFirstOfTheDay() {
        when(redis.opsForValue()).thenReturn(values);
        when(values.increment(argThat(RedisDailyQuotaStoreTest::isKeyOfUser42))).thenReturn(1L);

        assertThat(store().increment(42L)).isEqualTo(1L);

        // 36 小时：key 带着日期，过了当天就再也不会被读，比一天长就够
        verify(redis).expire(argThat(RedisDailyQuotaStoreTest::isKeyOfUser42), eq(Duration.ofHours(36)));
    }

    @Test
    void redisFailuresPropagateInsteadOfLettingTheRequestThrough() {
        // 连不上 Redis 不能悄悄放行：限额是用来控制模型调用开销的，计数没记上就当没发生等于没有限额
        when(redis.opsForValue()).thenThrow(new RedisConnectionFailureException("Connection refused"));

        assertThatThrownBy(() -> store().increment(7L)).isInstanceOf(RedisConnectionFailureException.class);
    }

    /** aifit:quota:42:<8 位日期> */
    private static boolean isKeyOfUser42(String key) {
        return key != null && key.matches("aifit:quota:42:\\d{8}");
    }

    private RedisDailyQuotaStore store() {
        return new RedisDailyQuotaStore(redis);
    }
}
