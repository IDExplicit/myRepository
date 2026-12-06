package com.aifitcoach.backend.controller;

import com.aifitcoach.backend.config.RequestContext;
import com.aifitcoach.backend.dto.BodyMetricsRequest;
import com.aifitcoach.backend.dto.InjuriesRequest;
import com.aifitcoach.backend.dto.MeDto;
import com.aifitcoach.backend.error.ValidationException;
import com.aifitcoach.backend.service.UserService;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/me")
public class MeController {

    private final UserService userService;

    public MeController(UserService userService) {
        this.userService = userService;
    }

    @GetMapping
    public MeDto me() {
        return userService.getMe(RequestContext.requireUserId());
    }

    /**
     * 部分更新：没出现的字段不变、显式 null 清空。
     * 用 JsonNode 接收是为了区分「没传」和「传了 null」，记录类型做不到。
     */
    @PutMapping("/profile")
    public MeDto updateProfile(@RequestBody JsonNode body) {
        if (body == null || !body.isObject()) {
            throw new ValidationException("请求体需是 JSON 对象");
        }
        return userService.updateProfile(RequestContext.requireUserId(), body);
    }

    /** 整体替换伤病列表 */
    @PutMapping("/injuries")
    public MeDto replaceInjuries(@Valid @RequestBody InjuriesRequest request) {
        return userService.replaceInjuries(RequestContext.requireUserId(), request.injuries());
    }

    /** 新增一次身体指标 */
    @PutMapping("/body-metrics")
    public MeDto addBodyMetrics(@Valid @RequestBody BodyMetricsRequest request) {
        return userService.addBodyMetric(RequestContext.requireUserId(), request);
    }
}
