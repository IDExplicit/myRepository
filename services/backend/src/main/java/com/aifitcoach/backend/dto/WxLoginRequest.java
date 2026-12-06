package com.aifitcoach.backend.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record WxLoginRequest(
        @NotBlank(message = "code 不能为空")
        @Size(max = 64, message = "code 格式不正确")
        String code) {
}
