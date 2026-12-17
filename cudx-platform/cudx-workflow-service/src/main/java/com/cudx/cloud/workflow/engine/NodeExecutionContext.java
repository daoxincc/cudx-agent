package com.cudx.cloud.workflow.engine;

import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;

import java.util.Map;

/**
 * 节点执行上下文，汇总当前实例、节点定义、轨迹记录及可变上下文变量。
 *
 * @param instance      当前流程实例
 * @param graph         当前版本 DAG 图
 * @param node          正在执行的节点定义
 * @param nodeExecution 当前节点执行轨迹记录
 * @param variables     全局可变上下文变量
 */
public record NodeExecutionContext(
        WfInstanceEntity instance,
        WorkflowGraph graph,
        WorkflowGraph.WorkflowNode node,
        WfNodeExecutionEntity nodeExecution,
        Map<String, Object> variables
) {}
