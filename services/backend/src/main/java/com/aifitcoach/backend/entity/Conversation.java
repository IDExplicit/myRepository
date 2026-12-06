package com.aifitcoach.backend.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 一个私教对话会话。历史消息在 message 表；summary 是更早对话的滚动摘要，
 * 每次请求连同最近若干条消息一起回传给 AI 服务（它自己不保存对话）。
 */
@Data
@TableName("conversation")
public class Conversation {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    /** 第一条用户消息的前 20 个字；还没有消息时为空 */
    private String title;

    private String summary;

    private LocalDateTime createdAt;

    /** 最近一次收到消息的时间；还没用过时为空 */
    private LocalDateTime updatedAt;
}
