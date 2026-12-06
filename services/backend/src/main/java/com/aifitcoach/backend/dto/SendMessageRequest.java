package com.aifitcoach.backend.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** POST /coach/conversations/{id}/messages：发一句话 */
public record SendMessageRequest(
        @NotBlank(message = "content 不能为空")
        @Size(max = 4000, message = "content 最长 4000 字")
        String content) {
}
