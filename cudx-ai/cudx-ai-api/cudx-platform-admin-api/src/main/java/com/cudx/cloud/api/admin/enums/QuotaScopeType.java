package com.cudx.cloud.api.admin.enums;

/**
 * AI Token 配额规则生效维度枚举。
 */
public enum QuotaScopeType {

    /** 租户级默认兜底配额 */
    TENANT_DEFAULT,

    /** 组织级默认配额（按用户当前激活组织生效） */
    ORG,

    /** 角色级配额（用户当前激活组织下命中多个角色时取最宽松额度） */
    ROLE,

    /** 个人专属配额（最高优先级，可单独提额、降额或设为 -1 豁免） */
    USER,

    /** 审批工作流组织业务池配额（按流程定义配置的 AI 成本归属组织生效） */
    WORKFLOW_ORG
}
