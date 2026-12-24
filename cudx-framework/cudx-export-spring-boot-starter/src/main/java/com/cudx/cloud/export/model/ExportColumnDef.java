package com.cudx.cloud.export.model;

import com.cudx.cloud.export.constant.ExportConstants;

import java.util.Objects;
import java.util.function.Function;

/**
 * 编程式 Excel 导出列定义。
 *
 * @param title          列标题
 * @param width          固定列宽（英文字符数，0 表示自动估算）
 * @param valueExtractor 行数据提取函数
 * @param datePattern    可选日期时间格式模板（为空时采用全局默认格式）
 * @param trueText       布尔真值展示文案
 * @param falseText      布尔假值展示文案
 * @param defaultValue   空值占位文案
 * @param <T>            行数据类型
 */
public record ExportColumnDef<T>(
        String title,
        int width,
        Function<T, Object> valueExtractor,
        String datePattern,
        String trueText,
        String falseText,
        String defaultValue
) {

    /**
     * 紧凑构造校验，确保列标题与取值器非空。
     */
    public ExportColumnDef {
        Objects.requireNonNull(title, "title must not be null");
        Objects.requireNonNull(valueExtractor, "valueExtractor must not be null");
        if (width < 0) {
            throw new IllegalArgumentException("width must not be negative");
        }
        trueText = trueText != null ? trueText : ExportConstants.DEFAULT_TRUE_TEXT;
        falseText = falseText != null ? falseText : ExportConstants.DEFAULT_FALSE_TEXT;
        defaultValue = defaultValue != null ? defaultValue : "";
    }

    /**
     * 创建自动列宽的导出列定义。
     *
     * @param title          列标题
     * @param valueExtractor 行数据取值器
     * @param <T>            行数据类型
     * @return 导出列定义
     */
    public static <T> ExportColumnDef<T> of(String title, Function<T, Object> valueExtractor) {
        return new ExportColumnDef<>(
                title,
                0,
                valueExtractor,
                "",
                ExportConstants.DEFAULT_TRUE_TEXT,
                ExportConstants.DEFAULT_FALSE_TEXT,
                ""
        );
    }

    /**
     * 创建指定固定列宽的导出列定义。
     *
     * @param title          列标题
     * @param width          固定列宽（字符数）
     * @param valueExtractor 行数据取值器
     * @param <T>            行数据类型
     * @return 导出列定义
     */
    public static <T> ExportColumnDef<T> of(String title, int width, Function<T, Object> valueExtractor) {
        return new ExportColumnDef<>(
                title,
                width,
                valueExtractor,
                "",
                ExportConstants.DEFAULT_TRUE_TEXT,
                ExportConstants.DEFAULT_FALSE_TEXT,
                ""
        );
    }

    /**
     * 创建带自定义日期格式模板的导出列定义。
     *
     * @param title          列标题
     * @param width          固定列宽（字符数）
     * @param datePattern    日期时间格式模板
     * @param valueExtractor 行数据取值器
     * @param <T>            行数据类型
     * @return 导出列定义
     */
    public static <T> ExportColumnDef<T> ofDate(
            String title,
            int width,
            String datePattern,
            Function<T, Object> valueExtractor
    ) {
        return new ExportColumnDef<>(
                title,
                width,
                valueExtractor,
                datePattern != null ? datePattern : "",
                ExportConstants.DEFAULT_TRUE_TEXT,
                ExportConstants.DEFAULT_FALSE_TEXT,
                ""
        );
    }
}
