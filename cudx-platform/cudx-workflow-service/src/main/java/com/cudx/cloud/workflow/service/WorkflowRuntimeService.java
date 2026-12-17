package com.cudx.cloud.workflow.service;

import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.workflow.dto.AddSignTaskRequest;
import com.cudx.cloud.workflow.dto.HandleTaskRequest;
import com.cudx.cloud.workflow.dto.ReturnTaskRequest;
import com.cudx.cloud.workflow.dto.StartInstanceRequest;
import com.cudx.cloud.workflow.dto.TransferTaskRequest;
import com.cudx.cloud.workflow.dto.WorkflowInstanceDetailVO;
import com.cudx.cloud.workflow.dto.WorkflowPageQuery;
import com.cudx.cloud.workflow.dto.WorkflowStartMetaVO;
import com.cudx.cloud.workflow.entity.WfCcRecordEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfTaskEntity;

import java.util.UUID;

/**
 * 流程运行实例与人工审批任务服务接口。
 */
public interface WorkflowRuntimeService {

    /**
     * 获取流程已发布版本的发起表单元数据与开始节点字段权限。
     *
     * @param tenantId     租户 ID
     * @param definitionId 流程定义 ID
     * @return 发起表单元数据视图对象
     */
    WorkflowStartMetaVO getStartMeta(String tenantId, UUID definitionId);

    /**
     * 发起新的流程实例并驱动引擎自动推进。
     *
     * @param user 当前发起人上下文
     * @param req  发起请求
     * @return 创建并推进后的流程实例
     */
    WfInstanceEntity startInstance(UserContext user, StartInstanceRequest req);

    /**
     * 分页查询全量流程实例（管理员监控视图）。
     *
     * @param tenantId 租户 ID
     * @param query    分页与筛选条件
     * @return 实例分页结果
     */
    PageResult<WfInstanceEntity> pageInstances(String tenantId, WorkflowPageQuery query);

    /**
     * 分页查询当前用户发起的流程实例。
     *
     * @param user  当前用户上下文
     * @param query 分页与筛选条件
     * @return 实例分页结果
     */
    PageResult<WfInstanceEntity> pageMyStarted(UserContext user, WorkflowPageQuery query);

    /**
     * 查询流程实例完整详情（含版本画布、表单 Schema、字段权限、执行轨迹与审批任务）。
     *
     * @param user       当前用户上下文
     * @param instanceId 实例 ID
     * @param taskId     可选的待办任务 ID（传入且为当前用户待办时按该节点权限返回）
     * @return 实例详情视图对象
     */
    WorkflowInstanceDetailVO getInstanceDetail(UserContext user, UUID instanceId, UUID taskId);

    /**
     * 终止或撤回运行中的流程实例，并自动作废所有未完成审批任务。
     *
     * @param user       操作人上下文
     * @param instanceId 实例 ID
     * @param reason     终止/撤回原因
     */
    void terminateInstance(UserContext user, UUID instanceId, String reason);

    /**
     * 分页查询当前用户的待办或已办任务。
     *
     * @param user  当前用户上下文
     * @param mode  查询模式（TODO / DONE）
     * @param query 分页与筛选条件
     * @return 任务分页结果
     */
    PageResult<WfTaskEntity> pageMyTasks(UserContext user, String mode, WorkflowPageQuery query);

    /**
     * 办理人工审批任务（同意或驳回），并按会签/或签/依次策略唤醒引擎继续推进或结束流程。
     *
     * @param user   审批人上下文
     * @param taskId 任务 ID
     * @param req    审批动作与意见
     * @return 更新后的流程实例
     */
    WfInstanceEntity handleTask(UserContext user, UUID taskId, HandleTaskRequest req);

    /**
     * 转办审批任务给指定目标人。
     *
     * @param user   当前审批人上下文
     * @param taskId 任务 ID
     * @param req    转办请求
     */
    void transferTask(UserContext user, UUID taskId, TransferTaskRequest req);

    /**
     * 对审批任务执行前加签或后加签。
     *
     * @param user   当前审批人上下文
     * @param taskId 任务 ID
     * @param req    加签请求
     */
    void addSignTask(UserContext user, UUID taskId, AddSignTaskRequest req);

    /**
     * 将审批任务退回至流程历史已执行过的指定节点。
     *
     * @param user   当前审批人上下文
     * @param taskId 任务 ID
     * @param req    退回请求
     * @return 退回并重新推进后的流程实例
     */
    WfInstanceEntity returnTask(UserContext user, UUID taskId, ReturnTaskRequest req);

    /**
     * 对执行失败（FAILED）的流程实例从失败节点手动重试。
     *
     * @param user       操作人上下文
     * @param instanceId 实例 ID
     * @return 重试后的流程实例
     */
    WfInstanceEntity retryFailedInstance(UserContext user, UUID instanceId);

    /**
     * 分页查询抄送给当前用户的流程记录。
     *
     * @param user  当前用户上下文
     * @param query 分页与筛选条件
     * @return 抄送记录分页结果
     */
    PageResult<WfCcRecordEntity> pageMyCc(UserContext user, WorkflowPageQuery query);

    /**
     * 标记单条抄送记录为已读。
     *
     * @param user 当前用户上下文
     * @param ccId 抄送记录 ID
     */
    void markCcRead(UserContext user, UUID ccId);

    /**
     * 将当前用户的全部未读抄送记录标记为已读。
     *
     * @param user 当前用户上下文
     */
    void markAllCcRead(UserContext user);
}
