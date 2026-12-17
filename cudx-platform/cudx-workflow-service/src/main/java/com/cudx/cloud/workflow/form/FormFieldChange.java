package com.cudx.cloud.workflow.form;

/**
 * 审批节点表单字段变更留痕记录。
 *
 * @param field    字段标识
 * @param label    字段标题
 * @param oldValue 修改前值
 * @param newValue 修改后值
 */
public record FormFieldChange(
        String field,
        String label,
        Object oldValue,
        Object newValue
) {}
