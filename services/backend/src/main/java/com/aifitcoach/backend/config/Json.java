package com.aifitcoach.backend.config;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;

/**
 * 存进 TEXT 列的 JSON（身体部位、肌肉、候选名、酸痛、设备、偏好等）统一在这里编解码。
 * 表里用 TEXT 而不是 JSON 类型，是为了迁移脚本能同时跑在 H2 和 MySQL 上。
 */
public final class Json {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private Json() {
    }

    public static ObjectMapper mapper() {
        return MAPPER;
    }

    public static String toJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return MAPPER.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("JSON 序列化失败", e);
        }
    }

    /** 列值为空或解析失败都返回空列表：历史数据损坏时宁可少展示，不要接口 500 */
    public static <T> List<T> fromJsonList(String json, Class<T> type) {
        if (json == null || json.isBlank()) {
            return new ArrayList<>();
        }
        try {
            return MAPPER.readValue(json, MAPPER.getTypeFactory().constructCollectionType(List.class, type));
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    public static <T> List<T> fromJsonList(String json, TypeReference<List<T>> type) {
        if (json == null || json.isBlank()) {
            return new ArrayList<>();
        }
        try {
            return MAPPER.readValue(json, type);
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }
}
