package com.aifitcoach.backend.service;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;

/**
 * refreshToken 的存储：refreshToken → 用户 ID，带过期时间。
 * 一个 refreshToken 只能换一次（轮换）：被用掉、被登出或者过期之后就不认了。
 * 本地开发和测试用内存实现，服务器用 Redis 实现，选哪个见 AuthStoreConfig。
 */
public interface SessionStore {

    /** 给用户签发一个不可猜测的 refreshToken */
    String create(Long userId);

    /** 取出 userId 并立刻作废这个 refreshToken（刷新时轮换用）；不存在或已过期返回 empty */
    Optional<Long> consume(String refreshToken);

    /** 登出作废 */
    void remove(String refreshToken);

    /**
     * refreshToken 就是 32 字节的安全随机数（base64url、不带填充）：里面不含任何信息，
     * 谁拿着它就是谁的凭证，所以只能靠足够长、猜不出来
     */
    static String newRefreshToken() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
