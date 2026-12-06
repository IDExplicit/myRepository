package com.aifitcoach.backend.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

public record BodyMetricDto(BigDecimal heightCm, BigDecimal weightKg, BigDecimal bodyFatPct, LocalDate measuredOn) {
}
