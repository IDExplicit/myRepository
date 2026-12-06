package com.aifitcoach.backend.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/** 入库后的完整训练记录 = 训练记录的结构 + id / createdAt / updatedAt */
public record TrainingSessionDetailDto(
        Long id,
        LocalDate date,
        String dateText,
        String name,
        Integer durationMin,
        BigDecimal sessionRpe,
        List<String> bodyParts,
        String location,
        String note,
        List<ExerciseDto> exercises,
        FeedbackDto feedback,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}
