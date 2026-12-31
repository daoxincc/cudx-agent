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
import com.cudx.cloud.common.exception.BusinessException;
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
import com.cudx.cloud.workflow.task.WorkflowTaskActionSupport;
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

    /** 催办成功后次日同一时刻允许再次提醒。 */
    private static final int REMINDER_INTERVAL_HOURS = 24;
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
        int manualTakeover = 0;
        int failed = 0;
        int scannedOverdue = 0;

        // 1. 独立催办扫描（remind_at <= now 且尚未到达硬截止时间 due_at）：
        //    记录本轮起始游标，从头扫描遇空页即结束；从上轮断点续扫时最多回卷一次且以起始游标为上界，防止整页边界反复回卷
        UUID remindStartCursor = remindCursor.get();
        UUID lastRemindId = remindStartCursor;
        boolean remindWrapped = false;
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
            if (remindWrapped && remindStartCursor != null) {
                remindQuery.le(WfTaskEntity::getId, remindStartCursor);
            }
            List<WfTaskEntity> remindTasks = taskMapper.selectPage(
                    new Page<>(1, BATCH_SIZE, false), remindQuery).getRecords();
            if (remindTasks == null || remindTasks.isEmpty()) {
                if (!remindWrapped && remindStartCursor != null) {
                    // 断点后已无剩余记录，回卷一次扫描头部至起始游标区间
                    remindWrapped = true;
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
                    if (tryRemind(task, now)) {
                        reminded++;
                    }
                } catch (Exception ex) {
                    failed++;
                    log.warn("发送工作流审批任务催办通知失败: taskId={}, error={}", task.getId(), ex.getMessage(), ex);
                }
            }
            UUID nextCursor = remindTasks.get(remindTasks.size() - 1).getId();
            if (remindTasks.size() < BATCH_SIZE || nextCursor == null || nextCursor.equals(lastRemindId)) {
                if (!remindWrapped && remindStartCursor != null) {
                    // 断点后尾部已扫完，回卷一次扫描头部至起始游标区间
                    remindWrapped = true;
                    lastRemindId = null;
                    continue;
                }
                remindReachedEnd = true;
                break;
            }
            if (remindWrapped && remindStartCursor != null && nextCursor.compareTo(remindStartCursor) >= 0) {
                remindReachedEnd = true;
                break;
            }
            lastRemindId = nextCursor;
        }
        remindCursor.set(remindReachedEnd ? null : lastRemindId);

        // 2. 硬截止时间到期扫描（due_at <= now）：
        //    记录本轮起始游标，从头扫描遇空页即结束；从上轮断点续扫时最多回卷一次且以起始游标为上界，
        //    保证单轮内同一任务 ID 至多处理一次，同时跨轮不饿死尾部任务
        UUID overdueStartCursor = overdueCursor.get();
        UUID lastOverdueId = overdueStartCursor;
        boolean overdueWrapped = false;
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
            if (overdueWrapped && overdueStartCursor != null) {
                overdueQuery.le(WfTaskEntity::getId, overdueStartCursor);
            }
            List<WfTaskEntity> overdueTasks = taskMapper.selectPage(
                    new Page<>(1, BATCH_SIZE, false), overdueQuery).getRecords();
            if (overdueTasks == null || overdueTasks.isEmpty()) {
                if (!overdueWrapped && overdueStartCursor != null) {
                    // 断点后已无剩余记录，回卷一次扫描头部至起始游标区间
                    overdueWrapped = true;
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
                        try {
                            if (taskActionSupport != null) {
                                taskActionSupport.autoApproveOverdueTask(sysUser, task.getId(), "审批超时，系统自动通过");
                            } else {
                                runtimeService.handleTask(sysUser, task.getId(),
                                        new HandleTaskRequest(TaskHandleAction.APPROVE, "审批超时，系统自动通过", null));
                            }
                            autoApproved++;
                        } catch (BusinessException ex) {
                            if (isFormValidationFailure(ex)) {
                                // 存量实例自动通过命中审批必填/表单校验规则：严禁跳过校验，转为人工接管并清除硬截止避免无限重试与死锁
                                if (!handoffAutoApproveToManual(task, now, ex.getMessage())) {
                                    continue;
                                }
                                manualTakeover++;
                                failed++;
                                log.warn("超时自动通过因表单校验未通过，已转为人工接管办理: taskId={}, messageCode={}, reason={}",
                                        task.getId(), ex.getMessageCode(), ex.getMessage());
                            } else {
                                throw ex;
                            }
                        }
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
                        if (tryRemind(task, now)) {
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
                if (!overdueWrapped && overdueStartCursor != null) {
                    // 断点后尾部已扫完，回卷一次扫描头部至起始游标区间
                    overdueWrapped = true;
                    lastOverdueId = null;
                    continue;
                }
                overdueReachedEnd = true;
                break;
            }
            if (overdueWrapped && overdueStartCursor != null && nextCursor.compareTo(overdueStartCursor) >= 0) {
                overdueReachedEnd = true;
                break;
            }
            lastOverdueId = nextCursor;
        }
        overdueCursor.set(overdueReachedEnd ? null : lastOverdueId);

        String summary = String.format("扫描超时任务 %d 条：催办 %d，自动通过 %d，自动驳回 %d，转人工接管 %d，失败 %d",
                scannedOverdue, reminded, autoApproved, autoRejected, manualTakeover, failed);
        return failed > 0 ? JobResult.fail(summary) : JobResult.success(summary);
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
     * 判断业务异常是否属于表单字段校验失败（如审批必填字段为空或数值/格式非法）。
     *
     * @param ex 业务异常对象
     * @return 为表单校验异常返回 {@code true}
     */
    private boolean isFormValidationFailure(BusinessException ex) {
        return ex != null
                && ex.getMessageCode() != null
                && ex.getMessageCode().startsWith("workflow.form.");
    }

    /**
     * 当超时自动通过因表单校验失败无法完成时，将任务转为人工接管：清除硬截止时间 {@code dueAt} 以解除人工办理死锁
     * 并防止定时任务无限重试，同时向审批人发送人工接管提醒通知。
     *
     * @param task   待接管的审批任务实体
     * @param now    当前时间
     * @param reason 表单校验失败说明
     * @return 是否由本轮完成接管
     */
    private boolean handoffAutoApproveToManual(WfTaskEntity task, OffsetDateTime now, String reason) {
        String safeReason = (reason != null && !reason.isBlank()) ? reason.trim() : "审批必填字段尚未填写";
        // 人工已办结、其他调度已接管或截止时间已调整时，不重复通知和计数。
        int updated = taskMapper.update(new LambdaUpdateWrapper<WfTaskEntity>()
                .eq(WfTaskEntity::getId, task.getId())
                .eq(WfTaskEntity::getStatus, WorkflowTaskStatus.PENDING.name())
                .eq(WfTaskEntity::getDueAt, task.getDueAt())
                .set(WfTaskEntity::getDueAt, null)
                .set(WfTaskEntity::getRemindAt, now.plusHours(REMINDER_INTERVAL_HOURS)));
        if (updated == 0) {
            return false;
        }
        try {
            NoticeSendCommand command = new NoticeSendCommand(
                    task.getTenantId(),
                    task.getOrgId(),
                    "wf-manual-takeover-" + task.getId() + "-" + System.currentTimeMillis(),
                    NoticeCategory.APPROVAL,
                    NoticeLevel.WARNING,
                    NoticeChannel.INBOX,
                    "超时自动通过失败，请人工办理：" + task.getInstanceTitle(),
                    "您的审批任务【" + task.getFlowName() + " - " + task.getNodeName()
                            + "】已超期，但因表单校验未通过（" + safeReason + "）无法自动通过，已转为人工接管，请及时补充并办理。",
                    List.of(task.getAssigneeId()),
                    "WORKFLOW_TASK",
                    task.getInstanceId().toString(),
                    "/workflow/tasks",
                    "system",
                    "工作流引擎",
                    Map.of("taskId", task.getId().toString(), "instanceId", task.getInstanceId().toString())
            );
            noticeSender.send(command);
        } catch (Exception notifyEx) {
            log.warn("发送超时自动通过转人工接管通知失败: taskId={}, error={}", task.getId(), notifyEx.getMessage());
        }
        return true;
    }

    /**
     * 普通和超时催办共用同一提醒时间，只有成功推进该时间的调度才能发送。
     *
     * @param task 扫描到的待办
     * @param now 本轮扫描时间
     * @return 是否调用通知接口成功
     */
    private boolean tryRemind(WfTaskEntity task, OffsetDateTime now) {
        if (task.getRemindAt() != null && now.isBefore(task.getRemindAt())) {
            return false;
        }
        OffsetDateTime next = now.plusHours(REMINDER_INTERVAL_HOURS);
        if (!changeReminderTime(task, task.getRemindAt(), next)) {
            return false;
        }
        try {
            sendRemindNotice(task, now);
            return true;
        } catch (RuntimeException ex) {
            // 只撤销本次更新，不覆盖已办结、转人工或重新排期的任务。
            if (!changeReminderTime(task, next, task.getRemindAt())) {
                log.debug("催办失败后任务状态已变化，跳过恢复提醒时间: taskId={}", task.getId());
            }
            throw ex;
        }
    }

    /**
     * 按待办状态、原截止时间与预期提醒时间执行条件更新。
     *
     * @param task 任务快照
     * @param expected 预期提醒时间，首次超时催办可能为空
     * @param replacement 更新后的提醒时间
     * @return 是否更新成功
     */
    private boolean changeReminderTime(WfTaskEntity task, OffsetDateTime expected, OffsetDateTime replacement) {
        return taskMapper.update(new LambdaUpdateWrapper<WfTaskEntity>()
                .eq(WfTaskEntity::getId, task.getId())
                .eq(WfTaskEntity::getStatus, WorkflowTaskStatus.PENDING.name())
                .isNull(task.getDueAt() == null, WfTaskEntity::getDueAt)
                .eq(task.getDueAt() != null, WfTaskEntity::getDueAt, task.getDueAt())
                .isNull(expected == null, WfTaskEntity::getRemindAt)
                .eq(expected != null, WfTaskEntity::getRemindAt, expected)
                .set(WfTaskEntity::getRemindAt, replacement)) > 0;
    }

    /**
     * 按本轮扫描时间区分普通催办和超时催办。
     *
     * @param task 待催办任务实体
     * @param now 本轮扫描时间
     */
    private void sendRemindNotice(WfTaskEntity task, OffsetDateTime now) {
        boolean overdue = task.getDueAt() != null && !now.isBefore(task.getDueAt());
        NoticeSendCommand command = new NoticeSendCommand(
                task.getTenantId(),
                task.getOrgId(),
                "wf-remind-" + task.getId() + "-" + System.currentTimeMillis(),
                NoticeCategory.APPROVAL,
                NoticeLevel.WARNING,
                NoticeChannel.INBOX,
                (overdue ? "审批超时催办：" : "审批催办：") + task.getInstanceTitle(),
                "您的审批任务【" + task.getFlowName() + " - " + task.getNodeName() + (overdue ? "】已超期，请尽快处理。" : "】待办理，请及时处理。"),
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
