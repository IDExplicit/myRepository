package com.aifitcoach.backend.dto;

import java.math.BigDecimal;
import java.util.List;

/** POST /equipment/recognize 的响应，字段见 app-api.md「器械识别」。source：knowledge_base / model_only / unknown */
public record EquipmentRecognitionDto(
        String requestId,
        EquipmentIdentificationDto identification,
        String equipmentId,
        String canonicalName,
        String source,
        MatchDto match,
        String category,
        List<String> targetMuscles,
        EquipmentGuideDto guide,
        EquipmentPersonalizationDto personalization,
        List<String> warnings,
        List<String> safetyFlags,
        List<String> advisories) {
}
