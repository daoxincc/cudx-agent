package com.cudx.cloud.workflow.form;

import java.math.BigDecimal;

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
        String patternMessage
) {}
