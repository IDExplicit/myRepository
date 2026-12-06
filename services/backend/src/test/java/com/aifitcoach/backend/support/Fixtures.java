package com.aifitcoach.backend.support;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** 测试夹具：AI 服务的假响应等放在 resources/fixtures 下，避免大段 JSON 内嵌在测试代码里 */
public final class Fixtures {

    /** AI 服务 POST /internal/v1/ai/training-extraction 的成功响应（snake_case，含 meta.calls） */
    public static final String AI_TRAINING_EXTRACTION = "/fixtures/ai-training-extraction.json";

    /** AI 服务 POST /internal/v1/ai/equipment-recognition 的成功响应（knowledge_base，含两步的 meta.calls） */
    public static final String AI_EQUIPMENT_RECOGNITION = "/fixtures/ai-equipment-recognition.json";

    private Fixtures() {
    }

    public static String read(String classpathLocation) throws IOException {
        try (InputStream in = Fixtures.class.getResourceAsStream(classpathLocation)) {
            assertThat(in).as("测试夹具 " + classpathLocation).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
