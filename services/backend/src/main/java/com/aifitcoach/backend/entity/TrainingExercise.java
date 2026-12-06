package com.aifitcoach.backend.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 训练里的一个动作。抽取结果（match、candidates、muscles）原样保存，
 * 方便以后按 exercise_id 做统计，即使现在还没有自己的动作库表。
 */
@Data
@TableName("training_exercise")
public class TrainingExercise {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long sessionId;

    /** 在这次训练里的顺序，从 0 开始 */
    private Integer orderNo;

    private String rawName;

    /** 动作库 ID，未收录时为空 */
    private String exerciseId;

    /** 标准名称，未收录时等于原话 */
    private String name;

    private String matchId;

    /** exact / alias / fuzzy / ambiguous / unknown */
    private String matchStatus;

    private BigDecimal matchScore;

    /** JSON 数组文本：ambiguous 时的候选 [{id, name, muscles, caution}]，muscles 和 caution 是选中该候选后该入库的值 */
    private String candidates;

    /** JSON 数组文本：练到的部位，第一个是主部位 */
    private String muscles;

    private String caution;

    private String note;
}
