package com.cudx.cloud.common.config;

import jakarta.annotation.PostConstruct;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.module.SimpleModule;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.TimeZone;

/**
 * CUDX 全局东八区（{@code Asia/Shanghai}）时区与 Jackson 3 时间序列化自动装配。
 * <p>
 * 统一解决以下三类跨服务时区漂移问题：
 * <ul>
 *   <li>确保微服务 JVM 默认时区统一为 {@code Asia/Shanghai}，避免容器未配置 {@code TZ} 时退化为 UTC；</li>
 *   <li>通过 Jackson 3 {@link JsonMapperBuilderCustomizer} 将所有 {@link OffsetDateTime}、{@link ZonedDateTime}、
 *       {@link Instant} 统一转换至东八区偏移（{@code +08:00}）输出标准 ISO-8601 字符串；</li>
 *   <li>兼容前端字符串截取展示与 {@code new Date(...)} 解析两种消费方式。</li>
 * </ul>
 */
@AutoConfiguration
public class CudxTimeZoneAutoConfiguration {

    /**
     * 平台统一业务时区：东八区（{@code Asia/Shanghai}）。
     */
    public static final ZoneId DEFAULT_ZONE_ID = ZoneId.of("Asia/Shanghai");

    /**
     * 初始化 JVM 默认时区为东八区（{@code Asia/Shanghai}）。
     */
    @PostConstruct
    public void initDefaultTimeZone() {
        TimeZone.setDefault(TimeZone.getTimeZone(DEFAULT_ZONE_ID));
    }

    /**
     * Jackson 3 东八区时间序列化定制配置（仅在类路径存在 Jackson 3 自动装配类时生效）。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({JsonMapperBuilderCustomizer.class, SimpleModule.class})
    static class JacksonTimeZoneConfiguration {

        /**
         * 注册全局 Jackson 3 {@link JsonMapperBuilderCustomizer}，将带时区时间类型统一按东八区（{@code +08:00}）序列化。
         *
         * @return Jackson 3 构建定制器
         */
        @Bean
        public JsonMapperBuilderCustomizer cudxTimeZoneJsonMapperCustomizer() {
            return builder -> {
                builder.defaultTimeZone(TimeZone.getTimeZone(DEFAULT_ZONE_ID));
                SimpleModule timeModule = new SimpleModule("cudx-timezone-module");
                timeModule.addSerializer(OffsetDateTime.class, new ValueSerializer<>() {
                    @Override
                    public void serialize(OffsetDateTime value, JsonGenerator gen, SerializationContext ctxt) {
                        if (value == null) {
                            gen.writeNull();
                            return;
                        }
                        OffsetDateTime shanghai = value.atZoneSameInstant(DEFAULT_ZONE_ID).toOffsetDateTime();
                        gen.writeString(DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(shanghai));
                    }
                });
                timeModule.addSerializer(ZonedDateTime.class, new ValueSerializer<>() {
                    @Override
                    public void serialize(ZonedDateTime value, JsonGenerator gen, SerializationContext ctxt) {
                        if (value == null) {
                            gen.writeNull();
                            return;
                        }
                        ZonedDateTime shanghai = value.withZoneSameInstant(DEFAULT_ZONE_ID);
                        gen.writeString(DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(shanghai));
                    }
                });
                timeModule.addSerializer(Instant.class, new ValueSerializer<>() {
                    @Override
                    public void serialize(Instant value, JsonGenerator gen, SerializationContext ctxt) {
                        if (value == null) {
                            gen.writeNull();
                            return;
                        }
                        OffsetDateTime shanghai = value.atZone(DEFAULT_ZONE_ID).toOffsetDateTime();
                        gen.writeString(DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(shanghai));
                    }
                });
                builder.addModule(timeModule);
            };
        }
    }
}
