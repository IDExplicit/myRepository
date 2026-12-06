package com.aifitcoach.backend.dto;

/** 常见错误动作、纠正方法，以及短期和长期风险 */
public record EquipmentCommonErrorDto(String error, String fix, String shortTermRisk, String longTermRisk) {
}
