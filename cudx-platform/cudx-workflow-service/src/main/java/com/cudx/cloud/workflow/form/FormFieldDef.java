package com.cudx.cloud.workflow.form;

import java.math.BigDecimal;
import java.util.List;

/**
 * 解析后的扁平表单字段定义（兼容 v1 平铺数组与 v2 栅格布局 Schema）。
 *
 * @param field           字段唯一标识（对应 formData 键名）
 * @param label           字段中文标题
 * @param widget          控件类型（INPUT / NUMBER / TEXTAREA / SELECT / RADIO / CHECKBOX / SWITCH / DATE / DATERANGE / DICT_SELECT / USER_SELECT / FILE_UPLOAD）
 * @param required        字段自身是否必填
 * @param requiredMessage 自定义必填提示
 * @param minLength       最小文本长度
 * @param maxLength       最大文本长度
 * @param min             最小数值
 * @param max             最大数值
 * @param pattern         正则表达式
 * @param patternMessage  正则校验失败提示
 * @param multiple               是否多选（适用于 SELECT 等支持多选的控件）
 * @param options                表单 Schema 内声明的静态选项值列表（仅限 SELECT / RADIO / CHECKBOX）
 * @param hasStaticOptionsConfig Schema 中是否显式声明了 {@code options} 数组（用于区分空选项数组 {@code []} 与未配置选项）
 */
public record FormFieldDef(
        String field,
        String label,
        String widget,
        boolean required,
        String requiredMessage,
        Integer minLength,
        Integer maxLength,
        BigDecimal min,
        BigDecimal max,
        String pattern,
        String patternMessage,
        boolean multiple,
        List<String> options,
        boolean hasStaticOptionsConfig
) {
    /**
     * 规范化构造器：确保 {@code options} 永不为 {@code null} 且不可变。
     */
    public FormFieldDef {
        options = options == null ? List.of() : List.copyOf(options);
    }

    /**
     * 兼容 13 参数构造器。
     *
     * @param field           字段唯一标识
     * @param label           字段中文标题
     * @param widget          控件类型
     * @param required        字段自身是否必填
     * @param requiredMessage 自定义必填提示
     * @param minLength       最小文本长度
     * @param maxLength       最大文本长度
     * @param min             最小数值
     * @param max             最大数值
     * @param pattern         正则表达式
     * @param patternMessage  正则校验失败提示
     * @param multiple        是否多选
     * @param options         静态选项值列表
     */
    public FormFieldDef(
            String field,
            String label,
            String widget,
            boolean required,
            String requiredMessage,
            Integer minLength,
            Integer maxLength,
            BigDecimal min,
            BigDecimal max,
            String pattern,
            String patternMessage,
            boolean multiple,
            List<String> options
    ) {
        this(field, label, widget, required, requiredMessage, minLength, maxLength, min, max, pattern, patternMessage,
                multiple, options, options != null && !options.isEmpty());
    }

    /**
     * 兼容历史 11 参数构造器（默认非多选且无静态选项列表）。
     *
     * @param field           字段唯一标识
     * @param label           字段中文标题
     * @param widget          控件类型
     * @param required        字段自身是否必填
     * @param requiredMessage 自定义必填提示
     * @param minLength       最小文本长度
     * @param maxLength       最大文本长度
     * @param min             最小数值
     * @param max             最大数值
     * @param pattern         正则表达式
     * @param patternMessage  正则校验失败提示
     */
    public FormFieldDef(
            String field,
            String label,
            String widget,
            boolean required,
            String requiredMessage,
            Integer minLength,
            Integer maxLength,
            BigDecimal min,
            BigDecimal max,
            String pattern,
            String patternMessage
    ) {
        this(field, label, widget, required, requiredMessage, minLength, maxLength, min, max, pattern, patternMessage,
                false, List.of(), false);
    }
}
