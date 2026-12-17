package com.cudx.cloud.api.workflow.enums;

/**
 * 工作流节点级表单字段权限枚举。
 */
public enum FieldPermission {
    /** 可修改（遵循字段自身校验规则） */
    EDIT,
    /** 可修改且在该节点强制必填 */
    REQUIRED,
    /** 只读显示（前端禁用，后端拒绝修改） */
    READONLY,
    /** 隐藏（前端不渲染，后端拒绝修改并在查询时脱敏剔除） */
    HIDDEN;

    /**
     * 判断该权限是否允许在当前节点编辑并写入字段值。
     *
     * @return true 表示可编辑写入
     */
    public boolean isWritable() {
        return this == EDIT || this == REQUIRED;
    }

    /**
     * 将字符串安全解析为字段权限枚举，非法值返回默认权限。
     *
     * @param raw          原始权限字符串
     * @param defaultValue 默认兜底权限
     * @return 解析后的权限枚举
     */
    public static FieldPermission parseOrDefault(String raw, FieldPermission defaultValue) {
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            return FieldPermission.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            return defaultValue;
        }
    }
}
