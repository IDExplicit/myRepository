package com.aifitcoach.backend.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 伤病记录。PUT /me/injuries 整体替换，所以没有更新时间 */
@Data
@TableName("injury_record")
public class InjuryRecord {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private String area;

    private String description;

    /** active：当前存在；history：既往 */
    private String status;

    private String medicalAdvice;

    private LocalDateTime createdAt;
}
