package com.aifitcoach.backend.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 一组训练。重量、次数等都可空（自重、计时动作）；set_type 见 app-api.md。
 */
@Data
@TableName("training_set")
public class TrainingSet {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long exerciseId;

    private Integer orderNo;

    private BigDecimal weightKg;

    /** 原本是磅、已换算成公斤 */
    private Boolean unitConverted;

    private Integer reps;

    private BigDecimal rpe;

    /** normal / warmup / bodyweight / dropset / failure / timed / distance */
    private String setType;

    private Integer durationSec;

    private Integer distanceM;

    private String note;
}
