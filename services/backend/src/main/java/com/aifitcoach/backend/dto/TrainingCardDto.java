package com.aifitcoach.backend.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 确认卡片（extract 的响应），也可作为入库请求体（POST /training/sessions）——
 * 前端把卡片改完原样回传。requestId / warnings 等抽取信息入库时忽略。
 */
public record TrainingCardDto(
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
        String requestId,
        List<String> warnings,
        List<String> unresolved,
        List<String> safetyFlags,
        List<String> advisories) {
}
