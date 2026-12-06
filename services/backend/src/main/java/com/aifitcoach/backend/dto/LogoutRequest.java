package com.aifitcoach.backend.dto;

import jakarta.validation.constraints.NotBlank;

/** POST /auth/logout 的请求体：作废这个 refreshToken。不带 Authorization 头 */
public record LogoutRequest(@NotBlank(message = "refreshToken 不能为空") String refreshToken) {
}
