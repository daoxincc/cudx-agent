package com.cudx.cloud.workflow.engine;

import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;

/**
 * 可插拔工作流节点执行器 SPI 接口。
 * <p>
 * 新增业务审批或 AI 编排节点只需实现本接口并声明为 Spring Bean，引擎自动按 {@link #supportedType()} 注册路由。
 */
public interface NodeExecutor {

    /**
     * 返回当前执行器支持的节点类型。
     *
     * @return 节点类型枚举
     */
    WorkflowNodeType supportedType();

    /**
     * 执行节点逻辑并返回引擎流转指令。
     *
     * @param context 节点执行上下文
     * @return 执行结果
     */
    NodeExecutionResult execute(NodeExecutionContext context);
}
