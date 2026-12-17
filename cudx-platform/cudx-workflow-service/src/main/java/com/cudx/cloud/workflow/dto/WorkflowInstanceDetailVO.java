package com.cudx.cloud.workflow.dto;

import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.entity.WfTaskEntity;

import java.util.List;
import java.util.Map;

/**
 * 流程实例完整详情视图对象（含版本快照画布、表单 Schema、有效字段权限、节点执行轨迹与审批任务列表）。
 *
 * @param instance         流程实例基本信息（隐藏字段已脱敏）
 * @param graphJson        当前实例绑定版本的 DAG 图 JSON
 * @param formSchema       当前实例绑定版本的表单 Schema JSON
 * @param fieldPermissions 当前视图对应的字段权限映射（审批态按节点权限，查看态按只读）
 * @param executions       节点执行轨迹列表（按开始时间升序）
 * @param tasks            审批任务列表（按创建时间升序）
 */
public record WorkflowInstanceDetailVO(
        WfInstanceEntity instance,
        String graphJson,
        String formSchema,
        Map<String, String> fieldPermissions,
        List<WfNodeExecutionEntity> executions,
        List<WfTaskEntity> tasks
) {}
