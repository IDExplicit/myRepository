-- V2：私教对话（会话与消息）。写法约束和 V1 相同：H2（MySQL 模式）和 MySQL 8 都要能执行。
-- AI 服务不保存对话，历史记录由业务后端保存：每次请求把滚动摘要和最近若干条消息一起发给它。

CREATE TABLE conversation (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    -- 第一条用户消息的前 20 个字；会话里还没有消息时为 NULL
    title VARCHAR(100),
    -- 更早对话的滚动摘要，AI 服务生成后由业务后端保存并在下次请求时回传
    summary TEXT,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    -- NULL 表示还没用过（接口里的 updatedAt 为 null），所以不能给默认值
    updated_at DATETIME
);
CREATE INDEX idx_conversation_user ON conversation (user_id, updated_at);

CREATE TABLE message (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    conversation_id BIGINT NOT NULL,
    -- user / assistant
    role VARCHAR(20) NOT NULL,
    content TEXT NOT NULL,
    -- JSON 数组文本：[pain_or_injury_mentioned, ...]
    safety_flags TEXT,
    disclaimer TEXT,
    -- 产生这条消息的那次请求的 X-Request-Id，两边日志按它对齐
    request_id VARCHAR(64),
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_message_conversation ON message (conversation_id, id);
