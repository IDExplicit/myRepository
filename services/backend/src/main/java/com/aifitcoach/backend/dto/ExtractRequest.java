package com.aifitcoach.backend.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;

/** POST /training/extract：date 是手机上的今天，用来解析「昨天」「周三」 */
public record ExtractRequest(
        @NotBlank(message = "text 不能为空")
        @Size(max = 4000, message = "text 最长 4000 字")
        String text,
        LocalDate date) {
}
