package com.aifitcoach.backend.service;

import com.aifitcoach.backend.config.AppProperties;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 把 refreshToken 存在内存里：本地开发和测试没有 Redis，用这个就能跑。
 * 后端一重启就全没了（所有人要重新登录），也只对单个实例有效，所以只适合本地；装配见 AuthStoreConfig。
 */
public class InMemorySessionStore implements SessionStore {

    private record Entry(Long userId, long expiresAt) {
    }

    private final Map<String, Entry> sessions = new ConcurrentHashMap<>();
    private final long ttlMillis;

    public InMemorySessionStore(AppProperties props) {
        this.ttlMillis = TimeUnit.DAYS.toMillis(props.getAuth().getRefreshTokenTtlDays());
    }

    @Override
    public String create(Long userId) {
        String token = SessionStore.newRefreshToken();
        sweep();
        sessions.put(token, new Entry(userId, System.currentTimeMillis() + ttlMillis));
        return token;
    }

    @Override
    public Optional<Long> consume(String token) {
        // 先 remove 再看：不管过没过期，用过一次就没了
        Entry entry = token == null ? null : sessions.remove(token);
        return entry != null && System.currentTimeMillis() < entry.expiresAt()
                ? Optional.of(entry.userId()) : Optional.empty();
    }

    @Override
    public void remove(String token) {
        if (token != null) {
            sessions.remove(token);
        }
    }

    /** 创建时顺手清理过期项，防止长期运行内存膨胀 */
    private void sweep() {
        if (sessions.size() < 1024) {
            return;
        }
        long now = System.currentTimeMillis();
        sessions.values().removeIf(e -> now >= e.expiresAt());
    }
}
