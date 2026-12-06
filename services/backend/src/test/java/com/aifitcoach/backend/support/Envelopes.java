package com.aifitcoach.backend.support;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.ResponseEntity;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 统一响应外壳（见 app-api.md「通用约定」）：/api/ 下成功响应的接口数据在 data 里。
 * 取 data 的同时检查外壳本身——成功时只有 code、message、data、requestId 四个字段，不会带 details。
 */
public final class Envelopes {

    private Envelopes() {
    }

    public static JsonNode data(ResponseEntity<JsonNode> response) {
        assertThat(response.getBody()).as("成功响应的响应体不能为空").isNotNull();
        return data(response.getBody());
    }

    /** envelope 是整个响应体；错误响应不走这里（它们的 data 是 null） */
    public static JsonNode data(JsonNode envelope) {
        assertThat(envelope.get("code").asText()).as("成功响应的 code，响应体 %s", envelope).isEqualTo("ok");
        assertThat(envelope.get("message").asText()).as("响应体 %s", envelope).isEqualTo("ok");
        assertThat(envelope.get("data")).as("成功响应必须带 data，响应体 %s", envelope).isNotNull();
        assertThat(envelope.fieldNames()).toIterable().as("成功响应只有四个字段，响应体 %s", envelope)
                .containsExactly("code", "message", "data", "requestId");
        return envelope.get("data");
    }
}
