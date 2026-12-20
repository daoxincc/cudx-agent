package com.cudx.cloud.api.runtime.enums;

import java.util.Locale;

/**
 * 统一无状态 AI 能力调用模式枚举。
 */
public enum AiInvokeMode {

    /** 引用 Prompt 工坊已发布或指定版本模板执行推理 */
    PROMPT,

    /** 按已发布 Agent 应用配置（模型 + Prompt + 知识库 + 业务工具）执行推理 */
    AGENT_APP,

    /** 加载技能中心已上线技能规范（SKILL.md）执行推理 */
    SKILL,

    /** 直接传入自定义系统提示词与用户提示词执行推理 */
    DIRECT;

    /**
     * 安全解析调用模式，为空或非法时默认返回 {@link #DIRECT}。
     *
     * @param raw 原始模式字符串
     * @return 解析后的枚举值
     */
    public static AiInvokeMode parseOrDefault(String raw) {
        if (raw == null || raw.isBlank()) {
            return DIRECT;
        }
        try {
            return AiInvokeMode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return DIRECT;
        }
    }
}
