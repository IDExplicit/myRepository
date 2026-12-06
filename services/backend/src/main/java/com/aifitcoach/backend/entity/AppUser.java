package com.aifitcoach.backend.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 登录身份：微信用户有 openid，开发者用户 openid 为空、按 display_name 复用 */
@Data
@TableName("app_user")
public class AppUser {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String openid;

    private String displayName;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
