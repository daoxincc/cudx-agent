package com.cudx.cloud.workflow.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.job.annotation.CudxJob;
import com.cudx.cloud.api.job.model.JobContext;
import com.cudx.cloud.api.job.model.JobResult;
import com.cudx.cloud.api.notify.NoticeSender;
import com.cudx.cloud.api.notify.dto.NoticeSendCommand;
import com.cudx.cloud.api.notify.enums.NoticeCategory;
import com.cudx.cloud.api.notify.enums.NoticeChannel;
import com.cudx.cloud.api.notify.enums.NoticeLevel;
import com.cudx.cloud.api.workflow.enums.TaskHandleAction;
import com.cudx.cloud.api.workflow.enums.WorkflowTaskStatus;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.workflow.dto.HandleTaskRequest;
import com.cudx.cloud.workflow.engine.WorkflowEngine;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfTaskEntity;
import com.cudx.cloud.workflow.enums.TaskTimeoutAction;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfTaskMapper;
import com.cudx.cloud.workflow.service.WorkflowRuntimeService;
import com.cudx.cloud.workflow.service.impl.WorkflowTaskActionSupport;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 工作流审批超时自动处理定时任务处理器。
 * <p>
 * 扫描 {@code wf_task} 中已超过 {@code due_at} 的 {@code PENDING} 待办任务，
 * 根据审批节点配置的 {@code timeoutAction}（REMIND / AUTO_APPROVE / AUTO_REJECT）自动执行催办、通过或驳回。
 */
@Slf4j
@Component
public class WorkflowTaskTimeoutJob {

    private static final int BATCH_SIZE = 100;
    private static final int MAX_PAGES_PER_RUN = 50;

    private final AtomicReference<UUID> remindCursor = new AtomicReference<>();
    private final AtomicReference<UUID> overdueCursor = new AtomicReference<>();

    private final WfTaskMapper taskMapper;
    private final WfInstanceMapper instanceMapper;
    private final WfDefinitionVersionMapper versionMapper;
    private final WorkflowEngine workflowEngine;
    private final WorkflowRuntimeService runtimeService;
    private final NoticeSender noticeSender;
    private WorkflowTaskActionSupport taskActionSupport;

    /** 注入审批任务动作支撑（用于系统超时直接失效并驳回，不依赖 handleTask(REJECT)）。 */
    @Autowired(required = false)
    public void setTaskActionSupport(WorkflowTaskActionSupport taskActionSupport) {
        this.taskActionSupport = taskActionSupport;
    }

    public WorkflowTaskTimeoutJob(
            WfTaskMapper taskMapper,
            WfInstanceMapper instanceMapper,
            WfDefinitionVersionMapper versionMapper,
            WorkflowEngine workflowEngine,
            WorkflowRuntimeService runtimeService,
            NoticeSender noticeSender
    ) {
        this.taskMapper = taskMapper;
        this.instanceMapper = instanceMapper;
        this.versionMapper = versionMapper;
        this.workflowEngine = workflowEngine;
        this.runtimeService = runtimeService;
        this.noticeSender = noticeSender;
    }

    /**
     * 定时扫描并处理已超时的待办审批任务。
     *
     * @param context 调度上下文
     * @return 执行结果摘要
     */
    @CudxJob(value = "workflowTaskTimeoutJob", description = "扫描超时工作流审批任务并执行催办/自动通过/自动驳回")
    public JobResult handleTimeoutTasks(JobContext context) {
        OffsetDateTime now = OffsetDateTime.now();
        int reminded = 0;
        int autoApproved = 0;
        int autoRejected = 0;
        int failed = 0;
        int scannedOverdue = 0;

        // 1. 独立催办扫描（remind_at <= now 且尚未到达硬截止时间 due_at）：
        //    按主键 id 稳定游标分页，若本轮达到页数上限则保留断点游标供下轮接续，防止超量积压时饿死尾部任务
        UUID lastRemindId = remindCursor.get();
        boolean remindReachedEnd = false;
        for (int page = 0; page < MAX_PAGES_PER_RUN; page++) {
            LambdaQueryWrapper<WfTaskEntity> remindQuery = new LambdaQueryWrapper<WfTaskEntity>()
                    .eq(WfTaskEntity::getStatus, WorkflowTaskStatus.PENDING.name())
                    .isNotNull(WfTaskEntity::getRemindAt)
                    .le(WfTaskEntity::getRemindAt, now)
                    .and(w -> w.isNull(WfTaskEntity::getDueAt).or().gt(WfTaskEntity::getDueAt, now))
                    .orderByAsc(WfTaskEntity::getId);
            if (lastRemindId != null) {
                remindQuery.gt(WfTaskEntity::getId, lastRemindId);
            }
            List<WfTaskEntity> remindTasks = taskMapper.selectPage(
                    new Page<>(1, BATCH_SIZE, false), remindQuery).getRecords();
            if (remindTasks == null || remindTasks.isEmpty()) {
                if (lastRemindId != null) {
                    // 断点后已无剩余记录，回卷从头继续本轮扫描
                    lastRemindId = null;
                    continue;
                }
                remindReachedEnd = true;
                break;
            }
            for (WfTaskEntity task : remindTasks) {
                if (task.getDueAt() != null && !now.isBefore(task.getDueAt())) {
                    continue;
                }
                try {
                    sendRemindNotice(task);
                    taskMapper.update(new LambdaUpdateWrapper<WfTaskEntity>()
                            .eq(WfTaskEntity::getId, task.getId())
                            .eq(WfTaskEntity::getStatus, WorkflowTaskStatus.PENDING.name())
                            .set(WfTaskEntity::getRemindAt, now.plusHours(24)));
                    reminded++;
                } catch (Exception ex) {
                    failed++;
                    log.warn("发送工作流审批任务催办通知失败: taskId={}, error={}", task.getId(), ex.getMessage(), ex);
                }
            }
            UUID nextCursor = remindTasks.get(remindTasks.size() - 1).getId();
            if (remindTasks.size() < BATCH_SIZE || nextCursor == null || nextCursor.equals(lastRemindId)) {
                remindReachedEnd = true;
                break;
            }
            lastRemindId = nextCursor;
        }
        remindCursor.set(remindReachedEnd ? null : lastRemindId);

        // 2. 硬截止时间到期扫描（due_at <= now）：
        //    按主键 id 稳定游标分页并跨轮次保留断点游标，即使积压超过 5000 条未到提醒间隔的 REMIND 任务，
        //    后续轮次也会从断点继续推进，绝不饿死排在后面的 AUTO_APPROVE / AUTO_REJECT 任务
        UUID lastOverdueId = overdueCursor.get();
        boolean overdueReachedEnd = false;
        for (int page = 0; page < MAX_PAGES_PER_RUN; page++) {
            LambdaQueryWrapper<WfTaskEntity> overdueQuery = new LambdaQueryWrapper<WfTaskEntity>()
                    .eq(WfTaskEntity::getStatus, WorkflowTaskStatus.PENDING.name())
                    .isNotNull(WfTaskEntity::getDueAt)
                    .le(WfTaskEntity::getDueAt, now)
                    .orderByAsc(WfTaskEntity::getId);
            if (lastOverdueId != null) {
                overdueQuery.gt(WfTaskEntity::getId, lastOverdueId);
            }
            List<WfTaskEntity> overdueTasks = taskMapper.selectPage(
                    new Page<>(1, BATCH_SIZE, false), overdueQuery).getRecords();
            if (overdueTasks == null || overdueTasks.isEmpty()) {
                if (lastOverdueId != null) {
                    // 断点后已无剩余记录，回卷从头继续本轮扫描
                    lastOverdueId = null;
                    continue;
                }
                overdueReachedEnd = true;
                break;
            }
            scannedOverdue += overdueTasks.size();

            for (WfTaskEntity task : overdueTasks) {
                try {
                    TaskTimeoutAction action = resolveTimeoutAction(task);
                    boolean controlledActionTask = task.getActionId() != null;
                    if (controlledActionTask && action == TaskTimeoutAction.AUTO_APPROVE) {
                        // 受控写动作任务强制关闭 AUTO_APPROVE，到期一律转入自动驳回失效
                        action = TaskTimeoutAction.AUTO_REJECT;
                    }
                    if (action == TaskTimeoutAction.AUTO_APPROVE) {
                        UserContext sysUser = buildSystemUser(task);
                        if (taskActionSupport != null) {
                            taskActionSupport.autoApproveOverdueTask(sysUser, task.getId(), "审批超时，系统自动通过");
                        } else {
                            runtimeService.handleTask(sysUser, task.getId(),
                                    new HandleTaskRequest(TaskHandleAction.APPROVE, "审批超时，系统自动通过", null));
                        }
                        autoApproved++;
                    } else if (action == TaskTimeoutAction.AUTO_REJECT || controlledActionTask) {
                        if (taskActionSupport != null) {
                            if (taskActionSupport.expireAndRejectTask(task.getId(), "审批超时，系统自动驳回失效")) {
                                autoRejected++;
                            }
                        } else {
                            failed++;
                            log.error("WorkflowTaskActionSupport 未就绪，无法使超时任务失效驳回: taskId={}", task.getId());
                        }
                    } else {
                        // REMIND 策略同样严格遵守 remind_at 间隔，避免每次调度重复骚扰
                        if (task.getRemindAt() == null || !now.isBefore(task.getRemindAt())) {
                            sendRemindNotice(task);
                            taskMapper.update(new LambdaUpdateWrapper<WfTaskEntity>()
                                    .eq(WfTaskEntity::getId, task.getId())
                                    .eq(WfTaskEntity::getStatus, WorkflowTaskStatus.PENDING.name())
                                    .set(WfTaskEntity::getRemindAt, now.plusHours(24)));
                            reminded++;
                        }
                    }
                } catch (Exception ex) {
                    failed++;
                    log.warn("处理已超期工作流审批任务失败: taskId={}, error={}", task.getId(), ex.getMessage(), ex);
                }
            }
            UUID nextCursor = overdueTasks.get(overdueTasks.size() - 1).getId();
            if (overdueTasks.size() < BATCH_SIZE || nextCursor == null || nextCursor.equals(lastOverdueId)) {
                overdueReachedEnd = true;
                break;
            }
            lastOverdueId = nextCursor;
        }
        overdueCursor.set(overdueReachedEnd ? null : lastOverdueId);

        String summary = String.format("扫描超时任务 %d 条：催办 %d，自动通过 %d，自动驳回 %d，失败 %d",
                scannedOverdue, reminded, autoApproved, autoRejected, failed);
        return JobResult.success(summary);
    }

    /**
     * 解析指定待办任务所属审批节点配置的超时处理策略，缺省回退为催办。
     *
     * @param task 待办审批任务
     * @return 超时处理策略枚举
     */
    private TaskTimeoutAction resolveTimeoutAction(WfTaskEntity task) {
        WfInstanceEntity instance = instanceMapper.selectById(task.getInstanceId());
        if (instance == null) {
            return TaskTimeoutAction.REMIND;
        }
        WfDefinitionVersionEntity version = versionMapper.selectOne(
                new LambdaQueryWrapper<WfDefinitionVersionEntity>()
                        .eq(WfDefinitionVersionEntity::getDefinitionId, instance.getDefinitionId())
                        .eq(WfDefinitionVersionEntity::getVersion, instance.getVersion())
        );
        if (version == null) {
            return TaskTimeoutAction.REMIND;
        }
        WorkflowGraph graph = workflowEngine.parseGraph(version.getGraphJson());
        WorkflowGraph.WorkflowNode node = graph.findNode(task.getNodeId());
        if (node == null) {
            return TaskTimeoutAction.REMIND;
        }
        return TaskTimeoutAction.parseOrDefault(node.safeConfig().get("timeoutAction"));
    }

    /**
     * 构造系统超时自动处理使用的执行人上下文。
     *
     * @param task 待办审批任务
     * @return 系统调度用户上下文
     */
    private UserContext buildSystemUser(WfTaskEntity task) {
        return new UserContext(
                task.getAssigneeId(),
                "系统超时调度",
                task.getTenantId(),
                Set.of("ADMIN"),
                Set.of("wf:task:handle"),
                true
        );
    }

    /**
     * 向任务审批人发送站内审批超时催办通知。
     *
     * @param task 待催办任务实体
     */
    private void sendRemindNotice(WfTaskEntity task) {
        NoticeSendCommand command = new NoticeSendCommand(
                task.getTenantId(),
                task.getOrgId(),
                "wf-remind-" + task.getId() + "-" + System.currentTimeMillis(),
                NoticeCategory.APPROVAL,
                NoticeLevel.WARNING,
                NoticeChannel.INBOX,
                "审批超时催办：" + task.getInstanceTitle(),
                "您的审批任务【" + task.getFlowName() + " - " + task.getNodeName() + "】已超期，请尽快处理。",
                List.of(task.getAssigneeId()),
                "WORKFLOW_TASK",
                task.getInstanceId().toString(),
                "/workflow/tasks",
                "system",
                "工作流引擎",
                Map.of("taskId", task.getId().toString(), "instanceId", task.getInstanceId().toString())
        );
        noticeSender.send(command);
    }
}
