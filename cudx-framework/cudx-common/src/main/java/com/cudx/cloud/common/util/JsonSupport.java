package com.cudx.cloud.common.util;

import cn.hutool.core.util.StrUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 基于 Jackson 3 {@link ObjectMapper} 的轻量 JSON 容错工具。
 * <p>
 * 仅复用各服务注入的 Spring {@link ObjectMapper} / {@code JsonMapper} Bean，不额外创建映射器实例、不引入第二套 JSON 引擎；
 * 统一收敛判空、异常捕获与安全回退样板逻辑。
 */
public final class JsonSupport {

    private static final Logger log = LoggerFactory.getLogger(JsonSupport.class);

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private static final TypeReference<List<String>> STRING_LIST_TYPE = new TypeReference<>() {
    };

    /** 私有构造器，禁止外部实例化 */
    private JsonSupport() {
    }

    /**
     * 将对象序列化为 JSON 字符串，为空或序列化失败时返回默认兜底串 {@code "{}"}。
     *
     * @param mapper Spring 管理的 Jackson 3 映射器
     * @param value  待序列化对象
     * @return JSON 字符串
     */
    public static String toJson(ObjectMapper mapper, Object value) {
        return toJson(mapper, value, "{}");
    }

    /**
     * 将对象序列化为 JSON 字符串，为空或序列化失败时返回指定兜底串。
     *
     * @param mapper   Spring 管理的 Jackson 3 映射器
     * @param value    待序列化对象
     * @param fallback 为空或序列化异常时的兜底字符串
     * @return JSON 字符串或兜底值
     */
    public static String toJson(ObjectMapper mapper, Object value, String fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            return mapper.writeValueAsString(value);
        } catch (JacksonException e) {
            log.warn("JSON 序列化失败，使用兜底值返回: type={}, reason={}",
                    value.getClass().getSimpleName(), e.getMessage());
            return fallback;
        }
    }

    /**
     * 将 JSON 字符串安全解析为可变 {@link Map}，为空或解析失败时返回空 Map。
     *
     * @param mapper Spring 管理的 Jackson 3 映射器
     * @param json   JSON 字符串
     * @return 解析后的 Map（永不为 {@code null}）
     */
    public static Map<String, Object> readMap(ObjectMapper mapper, String json) {
        if (StrUtil.isBlank(json)) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, Object> parsed = mapper.readValue(json, MAP_TYPE);
            return parsed == null ? new LinkedHashMap<>() : parsed;
        } catch (JacksonException e) {
            log.warn("JSON 解析为 Map 失败，回退空 Map: {}", e.getMessage());
            return new LinkedHashMap<>();
        }
    }

    /**
     * 将 JSON 数组字符串安全解析为可变字符串列表，为空或解析失败时返回空列表。
     *
     * @param mapper Spring 管理的 Jackson 3 映射器
     * @param json   JSON 数组字符串
     * @return 字符串列表（永不为 {@code null}）
     */
    public static List<String> readStringList(ObjectMapper mapper, String json) {
        return readList(mapper, json, STRING_LIST_TYPE);
    }

    /**
     * 将 JSON 数组字符串安全解析为指定元素类型的可变列表，为空或解析失败时返回空列表。
     *
     * @param mapper  Spring 管理的 Jackson 3 映射器
     * @param json    JSON 数组字符串
     * @param typeRef 目标列表类型引用
     * @param <T>     列表元素类型
     * @return 解析后的列表（永不为 {@code null}）
     */
    public static <T> List<T> readList(ObjectMapper mapper, String json, TypeReference<List<T>> typeRef) {
        if (StrUtil.isBlank(json)) {
            return new ArrayList<>();
        }
        try {
            List<T> parsed = mapper.readValue(json, typeRef);
            return parsed == null ? new ArrayList<>() : parsed;
        } catch (JacksonException e) {
            log.warn("JSON 解析为列表失败，回退空列表: {}", e.getMessage());
            return new ArrayList<>();
        }
    }

    /**
     * 将 JSON 字符串安全反序列化为目标对象，为空或解析失败时返回指定兜底对象。
     *
     * @param mapper   Spring 管理的 Jackson 3 映射器
     * @param json     JSON 字符串
     * @param type     目标类型
     * @param fallback 为空或解析失败时的兜底值
     * @param <T>      目标泛型
     * @return 反序列化对象或兜底值
     */
    public static <T> T readObject(ObjectMapper mapper, String json, Class<T> type, T fallback) {
        if (StrUtil.isBlank(json)) {
            return fallback;
        }
        try {
            T parsed = mapper.readValue(json, type);
            return parsed == null ? fallback : parsed;
        } catch (JacksonException e) {
            log.warn("JSON 解析为 {} 失败，回退默认值: {}", type.getSimpleName(), e.getMessage());
            return fallback;
        }
    }
}
