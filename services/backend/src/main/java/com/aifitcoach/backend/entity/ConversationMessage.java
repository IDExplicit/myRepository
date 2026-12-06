package com.aifitcoach.backend.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 会话里的一条消息（用户或助手）。表名 message；类名带上 Conversation 是为了和生成模型里的
 * client.model.ChatMessage1 区分开。
 */
@Data
@TableName("message")
public class ConversationMessage {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long conversationId;

    /** user / assistant */
    private String role;

    private String content;

    /** JSON 数组文本：这一条回复涉及的安全标记；用户消息为 [] */
    private String safetyFlags;

    /** 助手消息的免责声明，没有则为空 */
    private String disclaimer;

    /** 产生这条消息的那次请求的 X-Request-Id */
    private String requestId;

    private LocalDateTime createdAt;
}
