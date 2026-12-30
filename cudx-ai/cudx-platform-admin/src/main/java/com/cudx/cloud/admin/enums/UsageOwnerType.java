package com.cudx.cloud.admin.enums;

/**
 * Token 消耗账本归属主体类型枚举。
 */
public enum UsageOwnerType {

    /** 个人用户归属（对话等个人消费场景）。 */
    USER,

    /** 组织部门归属（工作流业务池等组织成本中心场景）。 */
    ORG,

    /** 平台后台系统任务归属。 */
    SYSTEM
}
