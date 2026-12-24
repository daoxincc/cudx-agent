package com.cudx.cloud.export.annotation;

import com.cudx.cloud.export.constant.ExportConstants;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 声明式 Excel 导出列注解，支持标注在 Java {@code record} 组件、普通 POJO 字段或无参 getter 方法上。
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.FIELD, ElementType.RECORD_COMPONENT, ElementType.METHOD})
public @interface ExportColumn {

    /**
     * 列标题文案。
     *
     * @return 表头标题
     */
    String title();

    /**
     * 列排序权重（升序排列，值越小越靠前）。
     *
     * @return 排序权重
     */
    int order() default 0;

    /**
     * 固定列宽（按英文字符数计）；为 0 时按内容自动估算列宽。
     *
     * @return 固定列宽字符数
     */
    int width() default 0;

    /**
     * 日期/时间字段的格式化模板（为空时使用全局配置 {@code cudx.export.default-date-time-pattern}）。
     *
     * @return 日期时间格式模板
     */
    String datePattern() default "";

    /**
     * 布尔值为 {@code true} 时的展示文案。
     *
     * @return 真值展示文案
     */
    String trueText() default ExportConstants.DEFAULT_TRUE_TEXT;

    /**
     * 布尔值为 {@code false} 时的展示文案。
     *
     * @return 假值展示文案
     */
    String falseText() default ExportConstants.DEFAULT_FALSE_TEXT;

    /**
     * 字段值为 {@code null} 时的默认占位文案。
     *
     * @return 空值占位文案
     */
    String defaultValue() default "";
}
