package com.cudx.cloud.workflow.enums;

/**
 * 我的审批任务分页查询模式枚举。
 */
public enum WorkflowTaskQueryMode {
    /** 我的待办任务 */
    TODO,
    /** 我的已办任务 */
    DONE;

    /** 默认查询模式常量（用于 Spring 注解编译期默认值） */
    public static final String DEFAULT_MODE = "TODO";
}
