package com.cudx.cloud.workflow.enums;

import java.util.Locale;

/**
 * 组织类型（ORG）参与者的成员展开模式枚举。
 */
public enum OrgParticipantMode {
    /** 仅展开为该组织的负责人 */
    LEADER,
    /** 展开为该组织的全部成员 */
    MEMBERS;

    /**
     * 安全解析组织展开模式，空值或非法值默认回退为 {@link #MEMBERS}。
     *
     * @param raw 原始模式配置值
     * @return 解析后的组织展开模式枚举
     */
    public static OrgParticipantMode parseOrDefault(Object raw) {
        if (raw == null || String.valueOf(raw).isBlank()) {
            return MEMBERS;
        }
        try {
            return OrgParticipantMode.valueOf(String.valueOf(raw).trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return MEMBERS;
        }
    }
}
