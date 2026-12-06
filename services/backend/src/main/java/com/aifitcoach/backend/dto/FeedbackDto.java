package com.aifitcoach.backend.dto;

import java.math.BigDecimal;
import java.util.List;

/** 训练反馈：酸痛部位、精力（1–5）、睡眠时长与质量（1–5） */
public record FeedbackDto(List<SorenessDto> soreness, Integer energy, BigDecimal sleepHours, Integer sleepQuality, String notes) {
}
