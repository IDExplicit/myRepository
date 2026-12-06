package com.aifitcoach.backend.dto;

import java.util.List;

/** GET /coach/conversations：最近用过的在前 */
public record ConversationListDto(List<ConversationDto> items) {
}
