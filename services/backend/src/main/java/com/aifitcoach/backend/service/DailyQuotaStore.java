package com.aifitcoach.backend.service;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

/**
 * 每日 AI 调用限额的计数：每个用户每天一个计数器，「今天」按服务器时区的自然日算，零点重新计数。
 * 限额计数和 refreshToken 共用同一个存储选择（app.auth.refresh-token-store）：本地开发和测试用内存实现，服务器用 Redis 实现，
 * 选哪个见 AuthStoreConfig。
 */
public interface DailyQuotaStore {

    /** 给这个用户今天的计数加一，返回加一之后的数 */
    long increment(long userId);

    /**
     * 今天的日期，yyyyMMdd，拼在 key 的末尾（内存实现是 <userId>:<yyyyMMdd>，Redis 实现是 aifit:quota:<userId>:<yyyyMMdd>）。
     * 放在接口上是让两个实现用同一种日期格式：以后要调整（比如指定时区）只改这一处
     */
    static String today() {
        return LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
    }
}
