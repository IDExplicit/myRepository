package com.aifitcoach.backend.dto;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * 会话里的一条消息。role 是 user / assistant。
 * 助手消息的 safetyFlags 和 disclaimer 是那一次回复的标记；用户消息分别是 [] 和 null。
 */
public record MessageDto(
        Long id,
        String role,
        String content,
        OffsetDateTime createdAt,
        List<String> safetyFlags,
        String disclaimer) {
}
