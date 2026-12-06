package com.aifitcoach.backend.client;

import com.aifitcoach.backend.client.model.CallInfo1;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/** 流式对话 meta 事件里业务后端要用的字段：calls 记 ai_call_log，summary 存回会话，其余落在助手消息上 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AiStreamMeta(
        @JsonProperty("summary") String summary,
        @JsonProperty("summary_updated") boolean summaryUpdated,
        @JsonProperty("safety_flags") List<String> safetyFlags,
        @JsonProperty("new_pain_areas") List<String> newPainAreas,
        @JsonProperty("disclaimer") String disclaimer,
        @JsonProperty("calls") List<CallInfo1> calls,
        @JsonProperty("request_id") String requestId,
        @JsonProperty("scenario") String scenario) {

    public AiStreamMeta {
        // 上游漏给数组时按空数组处理，调用方不用逐个判空
        safetyFlags = safetyFlags == null ? List.of() : safetyFlags;
        newPainAreas = newPainAreas == null ? List.of() : newPainAreas;
        calls = calls == null ? List.of() : calls;
    }
}
