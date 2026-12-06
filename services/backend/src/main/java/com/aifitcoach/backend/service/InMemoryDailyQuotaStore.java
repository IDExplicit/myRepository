package com.aifitcoach.backend.service;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * 把每日限额的计数存在内存里：本地开发和测试没有 Redis，用这个就能跑。
 * 后端一重启计数就清零（当天的额度重新开始算），多个实例各数各的，所以只适合单机；装配见 AuthStoreConfig。
 */
public class InMemoryDailyQuotaStore implements DailyQuotaStore {

    /** 表超过这个大小才清理：每个用户每天只占一行，平时没必要每来一个请求都扫一遍 */
    private static final int SWEEP_THRESHOLD = 1024;

    private final ConcurrentHashMap<String, LongAdder> counts = new ConcurrentHashMap<>();

    @Override
    public long increment(long userId) {
        String today = DailyQuotaStore.today();
        LongAdder counter = counts.computeIfAbsent(userId + ":" + today, key -> new LongAdder());
        counter.increment();
        sweepStaleDays(today);
        return counter.sum();
    }

    /**
     * 顺手清掉早于今天的 key，防止长期运行内存膨胀：过了零点，前一天的计数再也不会被读到。
     * 只删「更早」的，不删「不是今天」的：跨零点的那一瞬间，别的请求可能已经建好了新一天的 key，不能把它误删
     */
    private void sweepStaleDays(String today) {
        if (counts.size() < SWEEP_THRESHOLD) {
            return;
        }
        counts.keySet().removeIf(key -> dayOf(key).compareTo(today) < 0);
    }

    /** key 是 <userId>:<yyyyMMdd>，冒号后面就是日期。yyyyMMdd 按字符串比较就是按日期先后 */
    private static String dayOf(String key) {
        return key.substring(key.indexOf(':') + 1);
    }
}
