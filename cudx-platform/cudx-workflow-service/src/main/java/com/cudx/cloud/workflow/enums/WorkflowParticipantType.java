package com.cudx.cloud.workflow.enums;

import java.util.Locale;

/**
 * 工作流节点动态参与者配置类型枚举。
 */
public enum WorkflowParticipantType {
    /** 指定具体用户 */
    USER,
    /** 指定系统角色 */
    ROLE,
    /** 指定组织部门（按成员或负责人展开） */
    ORG,
    /** 按发起人维度动态解析（本人、直属/多级主管等） */
    STARTER,
    /** 从流程表单的人员字段动态提取用户 */
    FORM_USER;

    /**
     * 安全解析参与者类型，空值或未知值返回 {@code null}。
     *
     * @param raw 原始类型字符串
     * @return 解析后的参与者类型枚举，无法识别时返回 {@code null}
     */
    public static WorkflowParticipantType parseOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return WorkflowParticipantType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
