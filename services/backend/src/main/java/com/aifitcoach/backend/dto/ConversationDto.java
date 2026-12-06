package com.aifitcoach.backend.dto;

import java.time.OffsetDateTime;

/** 会话信息：列表项，也是 POST /coach/conversations 的响应 */
public record ConversationDto(Long id, String title, OffsetDateTime updatedAt, int messageCount) {
}
