package com.cudx.cloud.api.admin.enums;

/**
 * AI Token 消耗归属业务场景枚举。
 */
public enum AiUsageScene {

    /** 终端用户个人对话 */
    CHAT,

    /** 审批工作流 AI 节点 */
    WORKFLOW,

    /** 后台系统任务（记忆提取、定时调度等） */
    SYSTEM
}
