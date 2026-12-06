package com.aifitcoach.backend.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 用户档案（1:1）。app_user 只放登录身份，档案字段放这里；
 * available_equipment / preferences 是字符串数组，序列化成 JSON 存 TEXT 列。
 *
 * 档案字段都标了 updateStrategy = ALWAYS：PUT /me/profile 的语义是「显式传 null 表示清空」，
 * 而 MyBatis-Plus 的 updateById 默认跳过 null 字段，不标的话清空永远落不了库。
 * 这张表只由 UserService.updateProfile 整体读出再写回，所以把 null 一并写回去是安全的。
 */
@Data
@TableName("user_profile")
public class UserProfile {

    @TableId(value = "user_id", type = IdType.INPUT)
    private Long userId;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String nickname;

    /** male / female / other，可空 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String sex;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate birthDate;

    /** 增肌 / 减脂 / 力量 / 体能 / 体态改善 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String goal;

    /** 新手 / 初级 / 中级 / 高级 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String experienceLevel;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer trainingDaysPerWeek;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer sessionLengthMin;

    /** JSON 数组文本 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String availableEquipment;

    /** JSON 数组文本 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String preferences;

    private LocalDateTime updatedAt;
}
