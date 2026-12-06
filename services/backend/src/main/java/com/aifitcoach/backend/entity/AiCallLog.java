package com.aifitcoach.backend.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * AI 服务每次模型调用的记账。数据来自响应 meta.calls（CallInfo），
 * 成本和 token 是复盘 AI 效果、控制花销的依据。
 */
@Data
@TableName("ai_call_log")
public class AiCallLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 和业务侧同一个 X-Request-Id，两边日志按它对齐 */
    private String requestId;

    private Long userId;

    private String scenario;

    private String step;

    private String model;

    private String tier;

    private String promptVersion;

    private Integer attempt;

    /** ok / error 等 */
    private String status;

    private Integer latencyMs;

    private Integer promptTokens;

    private Integer completionTokens;

    private BigDecimal costYuan;

    private String error;

    private LocalDateTime createdAt;
}
