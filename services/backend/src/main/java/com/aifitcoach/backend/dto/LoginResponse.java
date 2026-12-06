package com.aifitcoach.backend.dto;

/**
 * 登录（wx-login / dev-login）和刷新（refresh）成功时的数据。
 * expiresIn 是 accessToken 的有效期（秒），客户端到点之前要拿 refreshToken 换新的一对。
 */
public record LoginResponse(String accessToken, String refreshToken, long expiresIn, UserBriefDto user) {
}
