package com.aifitcoach.backend.service;

import com.aifitcoach.backend.config.AppProperties;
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
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * Redis 实现的 refreshToken 存储，不连真实的 Redis：StringRedisTemplate 和 ValueOperations 都用 Mockito 模拟，
 * 验证 key 的前缀、TTL、取用走的是 GETDEL（取出和作废是同一条命令），以及 Redis 出错时异常会抛出去。
 */
@ExtendWith(MockitoExtension.class)
class RedisSessionStoreTest {

    private static final String PREFIX = "aifit:auth:refresh:";

    @Mock
    private StringRedisTemplate redis;
    @Mock
    private ValueOperations<String, String> values;

    private final AppProperties props = new AppProperties();

    @Test
    void createStoresTheUserIdUnderThePrefixedKeyWithTheRefreshTokenTtl() {
        props.getAuth().setRefreshTokenTtlDays(7);
        when(redis.opsForValue()).thenReturn(values);

        String token = store().create(7L);

        // 32 字节的随机数按 base64url 编码、不带填充，正好 43 个字符
        assertThat(token).matches("[A-Za-z0-9_-]{43}");
        verify(values).set(PREFIX + token, "7", Duration.ofDays(7));
    }

    @Test
    void consumeIsASingleAtomicGetAndDelete() {
        when(redis.opsForValue()).thenReturn(values);
        when(values.getAndDelete(PREFIX + "rt-1")).thenReturn("42");

        assertThat(store().consume("rt-1")).contains(42L);

        // 只发一条 GETDEL，不是先 GET 再 DEL：分成两步的话，并发的两次刷新可能都拿到同一个 refreshToken
        verify(values).getAndDelete(PREFIX + "rt-1");
        verifyNoMoreInteractions(values);
    }

    @Test
    void consumeReturnsEmptyForAnUnknownOrExpiredTokenAndForACorruptedValue() {
        when(redis.opsForValue()).thenReturn(values);
        when(values.getAndDelete(PREFIX + "gone")).thenReturn(null);
        when(values.getAndDelete(PREFIX + "corrupt")).thenReturn("not-a-user-id");

        assertThat(store().consume("gone")).isEmpty();
        assertThat(store().consume("corrupt")).isEmpty();
    }

    @Test
    void removeDeletesTheKey() {
        store().remove("rt-1");

        verify(redis).delete(PREFIX + "rt-1");
        verifyNoInteractions(values);
    }

    @Test
    void redisFailuresPropagateInsteadOfLookingLikeAnInvalidToken() {
        // 连不上 Redis 不能表现成「refreshToken 无效」：那会把一次 Redis 抖动变成所有人被登出
        when(redis.opsForValue()).thenThrow(new RedisConnectionFailureException("Connection refused"));

        assertThatThrownBy(() -> store().consume("rt-1")).isInstanceOf(RedisConnectionFailureException.class);
        assertThatThrownBy(() -> store().create(7L)).isInstanceOf(RedisConnectionFailureException.class);
    }

    private RedisSessionStore store() {
        return new RedisSessionStore(redis, props);
    }
}
