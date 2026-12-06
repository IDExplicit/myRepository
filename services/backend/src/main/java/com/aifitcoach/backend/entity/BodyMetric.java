package com.aifitcoach.backend.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** 身体指标，一个用户多条，快照里取最近一次 */
@Data
@TableName("body_metric")
public class BodyMetric {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private BigDecimal heightCm;

    private BigDecimal weightKg;

    private BigDecimal bodyFatPct;

    private LocalDate measuredOn;

    private LocalDateTime createdAt;
}
