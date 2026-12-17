package com.cudx.cloud.api.workflow.listener;

import java.util.Map;

/**
 * 工作流节点/任务事件监听统一下发载荷。
 *
 * @param eventId      全局唯一事件 ID（UUIDv7，业务服务可直接用作幂等键）
 * @param eventType    触发事件类型（NODE_ENTER / NODE_COMPLETE / TASK_CREATED / TASK_APPROVED / TASK_REJECTED）
 * @param tenantId     租户 ID
 * @param orgId        发起组织 ID
 * @param instanceId   流程实例 ID
 * @param bizKey       关联业务单据 ID
 * @param flowCode     流程定义编码
 * @param flowName     流程定义名称
 * @param nodeId       当前节点 ID
 * @param nodeName     当前节点名称
 * @param nodeType     当前节点类型
 * @param taskId       审批任务 ID（任务事件非空）
 * @param operatorId   当前操作人 ID
 * @param operatorName 当前操作人姓名
 * @param comment      审批/驳回意见
 * @param formData     当前最新申请表单数据
 * @param variables    当前流程上下文变量
 * @param extraParams  流程设计器中配置的静态扩展参数
 */
public record WorkflowListenerEvent(
        String eventId,
        String eventType,
        String tenantId,
        String orgId,
        String instanceId,
        String bizKey,
        String flowCode,
        String flowName,
        String nodeId,
        String nodeName,
        String nodeType,
        String taskId,
        String operatorId,
        String operatorName,
        String comment,
        Map<String, Object> formData,
        Map<String, Object> variables,
        Map<String, Object> extraParams
) {}
