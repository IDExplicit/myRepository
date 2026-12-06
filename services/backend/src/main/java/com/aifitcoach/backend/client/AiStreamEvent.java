package com.aifitcoach.backend.client;

import java.util.List;

/**
 * 流式对话（coach-chat/stream）的一个事件，格式见 ai-service-interfaces.md 第 6 节。
 * 按 type 只填对应的字段，其余为 null：start → advisories；delta → text；meta → meta；error → code / message。
 */
public record AiStreamEvent(String type, List<String> advisories, String text, AiStreamMeta meta, String code, String message) {
}
