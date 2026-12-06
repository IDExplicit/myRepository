package com.aifitcoach.backend.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 一次训练。日期列叫 training_date（date 是函数名，做列名容易踩坑）；
 * body_parts / soreness 是数组，存 JSON 文本；训练反馈拆成酸痛、精力、睡眠几个平铺列。
 */
@Data
@TableName("training_session")
public class TrainingSession {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private LocalDate trainingDate;

    /** 用户原话里的日期说法，仅展示 */
    private String dateText;

    private String name;

    private Integer durationMin;

    private BigDecimal sessionRpe;

    /** JSON 数组文本 */
    private String bodyParts;

    private String location;

    private String note;

    /** JSON 数组文本：[{area, severity, note}] */
    private String soreness;

    private Integer energy;

    private BigDecimal sleepHours;

    private Integer sleepQuality;

    private String feedbackNotes;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
