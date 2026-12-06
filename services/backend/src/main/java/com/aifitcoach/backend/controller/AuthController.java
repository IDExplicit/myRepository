package com.aifitcoach.backend.controller;

import com.aifitcoach.backend.dto.DevLoginRequest;
import com.aifitcoach.backend.dto.LoginResponse;
import com.aifitcoach.backend.dto.LogoutRequest;
import com.aifitcoach.backend.dto.RefreshRequest;
import com.aifitcoach.backend.dto.WxLoginRequest;
import com.aifitcoach.backend.service.AuthService;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 登录相关的四个接口都在拦截器的排除范围内（见 WebMvcConfig）：登录时还没有 token；
 * 刷新和登出要的凭证是请求体里的 refreshToken，不看 Authorization 头。
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    /** 微信登录失败（code 无效或过期）由 WxLoginFailedException 映射成 401 wx_login_failed */
    @PostMapping("/wx-login")
    public LoginResponse wxLogin(@Valid @RequestBody WxLoginRequest request) {
        return authService.wxLogin(request.code());
    }

    /** 只在 app.dev-login-enabled=true 的环境可用，否则 403 dev_login_disabled */
    @PostMapping("/dev-login")
    public LoginResponse devLogin(@Valid @RequestBody(required = false) DevLoginRequest request) {
        // 不带请求体和传 {} 等价，都算「没填 displayName」
        return authService.devLogin(request == null ? null : request.displayName());
    }

    /** refreshToken 无效（过期、已经用过、已登出）是 401 invalid_refresh_token；请求体里没带是 400 */
    @PostMapping("/refresh")
    public LoginResponse refresh(@Valid @RequestBody RefreshRequest request) {
        return authService.refresh(request.refreshToken());
    }

    /** 不论 refreshToken 原来是否有效都返回 204；没带是 400 */
    @PostMapping("/logout")
    // 没有返回值的方法 springdoc 默认写成 200；契约里是 204，显式标出来
    @ApiResponse(responseCode = "204", description = "已作废，没有响应体")
    public ResponseEntity<Void> logout(@Valid @RequestBody LogoutRequest request) {
        authService.logout(request.refreshToken());
        return ResponseEntity.noContent().build();
    }
}
