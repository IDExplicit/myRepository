package com.aifitcoach.backend.controller;

import com.aifitcoach.backend.config.RequestContext;
import com.aifitcoach.backend.dto.ExtractRequest;
import com.aifitcoach.backend.dto.TrainingCardDto;
import com.aifitcoach.backend.dto.TrainingSessionDetailDto;
import com.aifitcoach.backend.dto.TrainingSessionListDto;
import com.aifitcoach.backend.service.TrainingService;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

@RestController
@RequestMapping("/api/v1/training")
public class TrainingController {

    private final TrainingService trainingService;

    public TrainingController(TrainingService trainingService) {
        this.trainingService = trainingService;
    }

    /** 自然语言 → 确认卡片。不入库；date 是手机上的今天，用来解析「昨天」「周三」 */
    @PostMapping("/extract")
    public TrainingCardDto extract(@Valid @RequestBody ExtractRequest request) {
        LocalDate today = request.date() == null ? LocalDate.now() : request.date();
        return trainingService.extract(RequestContext.requireUserId(), request.text(), today);
    }

    /** 请求体就是确认卡片（requestId、warnings 等带了也忽略） */
    @PostMapping("/sessions")
    public TrainingSessionDetailDto save(@RequestBody TrainingCardDto card) {
        return trainingService.save(RequestContext.requireUserId(), card);
    }

    @GetMapping("/sessions")
    public TrainingSessionListDto list(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return trainingService.list(RequestContext.requireUserId(), from, to);
    }

    /** 不是自己的记录返回 404 */
    @GetMapping("/sessions/{id}")
    public TrainingSessionDetailDto get(@PathVariable Long id) {
        return trainingService.get(RequestContext.requireUserId(), id);
    }

    @DeleteMapping("/sessions/{id}")
    // 没有返回值的方法 springdoc 默认写成 200；契约里是 204，显式标出来
    @ApiResponse(responseCode = "204", description = "已删除，没有响应体")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        trainingService.delete(RequestContext.requireUserId(), id);
        return ResponseEntity.noContent().build();
    }
}
