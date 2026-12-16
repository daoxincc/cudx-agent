package com.cudx.cloud.api.notify.enums;

import java.util.Locale;

/**
 * 站内信发送范围类型枚举。
 */
public enum NoticeTargetType {

    /**
     * 发送给指定用户列表。
     */
    USER,

    /**
     * 发送给当前租户下的全体启用状态用户。
     */
    ALL;

    /**
     * 将字符串规范化为发送范围枚举，非法或为空时默认返回 {@link #USER}。
     *
     * @param raw 原始字符串
     * @return 规范化后的发送范围枚举
     */
    public static NoticeTargetType fromString(String raw) {
        if (raw == null || raw.isBlank()) {
            return USER;
        }
        try {
            return NoticeTargetType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return USER;
        }
    }
}
