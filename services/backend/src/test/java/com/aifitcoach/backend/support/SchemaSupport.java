package com.aifitcoach.backend.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * JSON Schema 校验工具：仓库契约在 services/backend 的上一级上一级，
 * 测试进程的工作目录就是 services/backend，所以用相对路径 ../../contracts。
 */
public final class SchemaSupport {

    public static final Path CONTRACTS = Path.of("../../contracts");
    public static final Path USER_CONTEXT_SCHEMA = CONTRACTS.resolve("user-context.schema.json");
    public static final Path AI_OPENAPI = CONTRACTS.resolve("ai-service.openapi.json");

    private static final JsonSchemaFactory FACTORY = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012);

    private SchemaSupport() {
    }

    public static JsonSchema fromFile(Path schemaFile) throws IOException {
        return FACTORY.getSchema(Files.readString(schemaFile, StandardCharsets.UTF_8));
    }

    /**
     * 取 OpenAPI 文档里 components/schemas 下的某个 schema。
     * 子 schema 里的 $ref 指向 #/components/schemas/...，所以外面包一层、把 components 带上才能解析。
     */
    public static JsonSchema openApiComponent(String name) throws IOException {
        ObjectMapper mapper = new ObjectMapper();
        JsonNode doc = mapper.readTree(Files.readString(AI_OPENAPI, StandardCharsets.UTF_8));
        String wrapper = "{\"$ref\":\"#/components/schemas/" + name + "\",\"components\":"
                + mapper.writeValueAsString(doc.get("components")) + "}";
        return FACTORY.getSchema(wrapper);
    }

    public static void assertValid(JsonSchema schema, JsonNode node, String what) {
        Set<ValidationMessage> errors = schema.validate(node);
        assertThat(errors).as(what).isEmpty();
    }

    public static void assertInvalid(JsonSchema schema, JsonNode node, String what) {
        Set<ValidationMessage> errors = schema.validate(node);
        assertThat(errors).as(what).isNotEmpty();
    }
}
