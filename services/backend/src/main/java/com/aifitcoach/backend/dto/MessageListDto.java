package com.aifitcoach.backend.dto;

import java.util.List;

/** GET /coach/conversations/{id}/messages：按时间正序 */
public record MessageListDto(List<MessageDto> items) {
}
