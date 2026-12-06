package com.aifitcoach.backend.dto;

import java.math.BigDecimal;
import java.util.List;

/** 视觉模型看到的东西：名称、把握、画面里能确认的结构、拿不准时的候选 */
public record EquipmentIdentificationDto(
        String name,
        String category,
        BigDecimal confidence,
        List<String> visibleParts,
        List<EquipmentCandidateDto> candidates,
        String description) {
}
