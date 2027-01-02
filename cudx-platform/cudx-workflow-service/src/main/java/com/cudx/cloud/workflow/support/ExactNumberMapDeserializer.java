package com.cudx.cloud.workflow.support;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ValueDeserializer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工作流表单高精度 JSON 反序列化器：在首次流式解析 JSON Token 时将所有浮点字面量直接读取为 {@link java.math.BigDecimal}，
 * 避免默认 {@code Double} 或 {@code DoubleNode} 在进入业务校验前引发十进制精度丢失。
 */
@Slf4j
public class ExactNumberMapDeserializer extends ValueDeserializer<Map<String, Object>> {

    private static final TypeReference<LinkedHashMap<String, Object>> LINKED_MAP_TYPE =
            new TypeReference<>() {};

    /**
     * 将 JSON 对象流式反序列化为保留十进制数值精度的有序 Map。
     *
     * @param parser JSON 解析器
     * @param ctxt   反序列化上下文
     * @return 有序键值映射，节点为 null 时返回 null
     */
    @Override
    public Map<String, Object> deserialize(JsonParser parser, DeserializationContext ctxt) {
        JsonToken token = parser.currentToken();
        if (token == null) {
            token = parser.nextToken();
        }
        if (token == JsonToken.VALUE_NULL) {
            return null;
        }
        if (token != JsonToken.START_OBJECT) {
            parser.skipChildren();
            return new LinkedHashMap<>();
        }
        return readObject(parser);
    }

    /**
     * 使用高精度浮点模式将 JSON 字符串安全解析为有序 Map，失败时记录中文告警并返回空 Map。
     *
     * @param objectMapper Jackson 序列化器
     * @param json         待解析 JSON 字符串
     * @return 保留十进制精度的有序键值映射
     */
    public static Map<String, Object> readExactMap(ObjectMapper objectMapper, String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, Object> parsed = objectMapper
                    .readerFor(LINKED_MAP_TYPE)
                    .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                    .readValue(json);
            return parsed != null ? parsed : new LinkedHashMap<>();
        } catch (Exception ex) {
            log.warn("高精度解析工作流 JSON 映射失败，原因：{}", ex.getMessage());
            return new LinkedHashMap<>();
        }
    }

    /**
     * 递归流式读取 JSON 对象为有序键值映射。
     *
     * @param parser JSON 解析器（当前位于 START_OBJECT）
     * @return 有序键值映射
     */
    private static Map<String, Object> readObject(JsonParser parser) {
        Map<String, Object> result = new LinkedHashMap<>();
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            String fieldName = parser.currentName();
            JsonToken valueToken = parser.nextToken();
            result.put(fieldName, readValue(parser, valueToken));
        }
        return result;
    }

    /**
     * 递归流式读取 JSON 数组为列表。
     *
     * @param parser JSON 解析器（当前位于 START_ARRAY）
     * @return 转换后的列表
     */
    private static List<Object> readArray(JsonParser parser) {
        List<Object> list = new ArrayList<>();
        JsonToken token;
        while ((token = parser.nextToken()) != JsonToken.END_ARRAY) {
            list.add(readValue(parser, token));
        }
        return list;
    }

    /**
     * 根据当前 JSON Token 读取对应 Java 值，浮点数字直接通过 {@link JsonParser#getDecimalValue()} 保留十进制精度。
     *
     * @param parser JSON 解析器
     * @param token  当前值 Token
     * @return 转换后的 Java 对象
     */
    private static Object readValue(JsonParser parser, JsonToken token) {
        if (token == null || token == JsonToken.VALUE_NULL) {
            return null;
        }
        return switch (token) {
            case START_OBJECT -> readObject(parser);
            case START_ARRAY -> readArray(parser);
            case VALUE_NUMBER_FLOAT -> parser.getDecimalValue();
            case VALUE_NUMBER_INT -> parser.getNumberValue();
            case VALUE_TRUE -> Boolean.TRUE;
            case VALUE_FALSE -> Boolean.FALSE;
            case VALUE_STRING -> parser.getString();
            default -> parser.getValueAsString();
        };
    }
}
