package com.aifitcoach.backend.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/** GET /me 的响应结构，见 app-api.md「我」 */
public record MeDto(
        Long id,
        String displayName,
        String nickname,
        String sex,
        LocalDate birthDate,
        String goal,
        String experienceLevel,
        Integer trainingDaysPerWeek,
        Integer sessionLengthMin,
        List<String> availableEquipment,
        List<String> preferences,
        List<InjuryDto> injuries,
        BodyMetricDto bodyMetrics,
        OffsetDateTime createdAt) {
}
