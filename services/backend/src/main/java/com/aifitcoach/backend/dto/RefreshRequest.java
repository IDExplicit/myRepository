package com.aifitcoach.backend.dto;

import jakarta.validation.constraints.NotBlank;

/** POST /auth/refresh 的请求体。不带 Authorization 头，凭证就是这个 refreshToken */
public record RefreshRequest(@NotBlank(message = "refreshToken 不能为空") String refreshToken) {
}
