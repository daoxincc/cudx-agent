package com.cudx.cloud.audit.enums;

import java.util.Locale;

/**
 * 审计合规导出文件格式枚举。
 */
public enum AuditExportFormat {

    /** Excel 电子表格格式（xlsx）。 */
    XLSX("xlsx"),

    /** 带水印 JSON 封套格式（json）。 */
    JSON("json");

    private final String code;

    AuditExportFormat(String code) {
        this.code = code;
    }

    /**
     * 获取小写格式编码。
     *
     * @return 格式编码（{@code xlsx} / {@code json}）
     */
    public String code() {
        return code;
    }

    /**
     * 判断给定格式字符串是否为 JSON 格式（大小写不敏感）。
     *
     * @param raw 原始格式字符串
     * @return 为 JSON 格式返回 {@code true}
     */
    public static boolean isJson(String raw) {
        return raw != null && JSON.code.equalsIgnoreCase(raw.trim());
    }

    /**
     * 解析导出格式字符串，空值或未识别格式默认返回 {@link #XLSX}。
     *
     * @param raw 原始格式字符串
     * @return 解析后的导出格式枚举
     */
    public static AuditExportFormat parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return XLSX;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        for (AuditExportFormat format : values()) {
            if (format.code.equals(normalized)) {
                return format;
            }
        }
        return XLSX;
    }
}
