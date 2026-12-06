package com.aifitcoach.backend.dto;

import java.util.List;
import java.util.Map;

/** 器械库里的使用资料；没收录（model_only / unknown）时为 null */
public record EquipmentGuideDto(
        List<String> setup,
        List<String> steps,
        String breathing,
        List<EquipmentCommonErrorDto> commonErrors,
        List<EquipmentAlternativeDto> alternatives,
        /** 难度变式，键是 easier / harder 这类。app-api.md 的示例里没列它，小程序有值才展示 */
        Map<String, String> variations) {
}
