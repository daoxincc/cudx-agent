package com.cudx.cloud.api.workflow.listener;

/**
 * 平台内部业务微服务实现工作流事件联动的统一处理器接口。
 */
@FunctionalInterface
public interface WorkflowEventListener {

    /**
     * 处理工作流节点或任务生命周期事件。
     *
     * @param event 工作流事件载荷
     * @return 处理结果（可回写流程变量或在同步模式下阻断操作）
     */
    WorkflowListenerResult onEvent(WorkflowListenerEvent event);
}
