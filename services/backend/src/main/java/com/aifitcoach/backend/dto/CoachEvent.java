package com.aifitcoach.backend.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * POST /coach/conversations/{id}/messages 的 SSE 事件，一行一个 data: <json>，字段见 app-api.md。
 * 四种 type（start / delta / meta / error）共用这一个结构，各自用不到的字段不输出。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record CoachEvent(
        String type,
        String requestId,
        List<String> advisories,
        String text,
        MessageDto userMessage,
        MessageDto assistantMessage,
        ConversationDto conversation,
        Boolean summaryUpdated,
        List<String> newPainAreas,
        String code,
        String message) {

    /** 流开始。advisories 是就医提醒，必须先于回复内容到达 */
    public static CoachEvent start(String requestId, List<String> advisories) {
        return new CoachEvent("start", requestId, advisories, null, null, null, null, null, null, null, null);
    }

    public static CoachEvent delta(String text) {
        return new CoachEvent("delta", null, null, text, null, null, null, null, null, null, null);
    }

    /** 这一轮结束：两条消息都已入库 */
    public static CoachEvent meta(String requestId, MessageDto userMessage, MessageDto assistantMessage,
                                  ConversationDto conversation, boolean summaryUpdated, List<String> newPainAreas) {
        return new CoachEvent("meta", requestId, null, null, userMessage, assistantMessage, conversation,
                summaryUpdated, newPainAreas, null, null);
    }

    /** message 是可以直接给用户看的中文；上游的原文只写日志 */
    public static CoachEvent error(String code, String message) {
        return new CoachEvent("error", null, null, null, null, null, null, null, null, code, message);
    }
}
