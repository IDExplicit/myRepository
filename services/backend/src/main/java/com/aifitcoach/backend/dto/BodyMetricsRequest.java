package com.aifitcoach.backend.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

/** PUT /me/body-metrics：按测量日期记录身体指标（同一天只留一条，再记一次视为更正），measuredOn 缺省为当天 */
public record BodyMetricsRequest(BigDecimal heightCm, BigDecimal weightKg, BigDecimal bodyFatPct, LocalDate measuredOn) {
}
