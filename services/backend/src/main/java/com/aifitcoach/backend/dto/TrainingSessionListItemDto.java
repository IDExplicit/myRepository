package com.aifitcoach.backend.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** GET /training/sessions 列表项：只有概要，动作和组的明细不返回 */
public record TrainingSessionListItemDto(
        Long id,
        LocalDate date,
        String name,
        Integer durationMin,
        BigDecimal sessionRpe,
        List<String> bodyParts,
        Integer exerciseCount,
        Integer setCount) {
}
