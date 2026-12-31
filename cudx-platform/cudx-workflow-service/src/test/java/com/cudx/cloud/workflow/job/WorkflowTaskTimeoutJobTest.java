package com.cudx.cloud.workflow.job;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.job.model.JobContext;
import com.cudx.cloud.api.job.model.JobResult;
import com.cudx.cloud.api.notify.NoticeSender;
import com.cudx.cloud.api.notify.dto.NoticeSendCommand;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import org.apache.ibatis.type.ObjectTypeHandler;
import com.cudx.cloud.workflow.engine.WorkflowEngine;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfTaskEntity;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfTaskMapper;
import com.cudx.cloud.workflow.task.WorkflowTaskActionSupport;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link WorkflowTaskTimeoutJob} 审批催办与失效超时单元测试（覆盖 Wave 1 G1 受控动作禁用 AUTO_APPROVE 与催办不顺延 dueAt）。
 */
@ExtendWith(MockitoExtension.class)
class WorkflowTaskTimeoutJobTest {

    @Mock
    private WfTaskMapper taskMapper;

    @Mock
    private WfInstanceMapper instanceMapper;

    @Mock
    private WfDefinitionVersionMapper versionMapper;

    @Mock
    private WorkflowEngine workflowEngine;

    @Mock
    private WorkflowTaskActionSupport taskActionSupport;

    @Mock
    private NoticeSender noticeSender;

    private WorkflowTaskTimeoutJob job;

    @BeforeAll
    static void initTableInfo() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.getTypeHandlerRegistry().register(UUID.class, ObjectTypeHandler.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(configuration, ""), WfTaskEntity.class);
    }

    @BeforeEach
    void setUp() {
        job = new WorkflowTaskTimeoutJob(
                taskMapper, instanceMapper, versionMapper, workflowEngine,
                taskActionSupport, noticeSender);
    }

    @Test
    void handleTimeoutTasks_splitsRemindAndDueAtAndForbidsAutoApproveOnControlledAction() {
        when(taskMapper.update(any())).thenReturn(1);
        OffsetDateTime fixedDueAt = OffsetDateTime.now().plusHours(12);
        WfTaskEntity remindTask = overdueTask("node_remind");
        remindTask.setDueAt(fixedDueAt);
        remindTask.setRemindAt(OffsetDateTime.now().minusMinutes(10));

        WfTaskEntity normalApproveTask = overdueTask("node_approve");
        WfTaskEntity controlledApproveTask = overdueTask("node_controlled_approve");
        controlledApproveTask.setActionId(UUID.randomUUID());
        WfTaskEntity rejectTask = overdueTask("node_reject");

        Page<WfTaskEntity> remindPage = new Page<>(1, 100);
        remindPage.setRecords(List.of(remindTask));
        Page<WfTaskEntity> overduePage = new Page<>(1, 100);
        overduePage.setRecords(List.of(normalApproveTask, controlledApproveTask, rejectTask));
        when(taskMapper.selectPage(any(), any(LambdaQueryWrapper.class)))
                .thenReturn(remindPage, overduePage);

        UUID defId = UUID.randomUUID();
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setDefinitionId(defId);
        inst.setVersion(1);
        when(instanceMapper.selectById(any())).thenReturn(inst);

        WfDefinitionVersionEntity version = new WfDefinitionVersionEntity();
        version.setGraphJson("{}");
        when(versionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(version);

        WorkflowGraph graph = new WorkflowGraph(List.of(
                new WorkflowGraph.WorkflowNode("node_remind", "APPROVAL", "催办节点", Map.of(), Map.of("timeoutAction", "REMIND")),
                new WorkflowGraph.WorkflowNode("node_approve", "APPROVAL", "普通自动通过节点", Map.of(), Map.of("timeoutAction", "AUTO_APPROVE")),
                new WorkflowGraph.WorkflowNode("node_controlled_approve", "APPROVAL", "受控动作审批节点", Map.of(), Map.of(
                        "timeoutAction", "AUTO_APPROVE",
                        "controlledActionCode", "erp.order.modify"
                )),
                new WorkflowGraph.WorkflowNode("node_reject", "APPROVAL", "自动驳回节点", Map.of(), Map.of("timeoutAction", "AUTO_REJECT"))
        ), List.of());
        when(workflowEngine.parseGraph("{}")).thenReturn(graph);
        when(taskActionSupport.expireAndRejectTask(any(), anyString())).thenReturn(true);

        JobContext ctx = new JobContext(
                UUID.randomUUID(), UUID.randomUUID(), "workflowTaskTimeoutJob", "workflowTaskTimeoutJob", "", 0, 1, "trace-1");
        JobResult res = job.handleTimeoutTasks(ctx);

        assertTrue(res.ok());
        assertTrue(res.message().contains("催办 1"));
        assertTrue(res.message().contains("自动通过 1"));
        assertTrue(res.message().contains("自动驳回 2"));

        // 催办只顺延 remindAt，绝不修改 dueAt
        ArgumentCaptor<NoticeSendCommand> notice = ArgumentCaptor.forClass(NoticeSendCommand.class);
        verify(noticeSender).send(notice.capture());
        assertEquals("审批催办：" + remindTask.getInstanceTitle(), notice.getValue().title());
        assertTrue(notice.getValue().content().contains("待办理"));
        verify(taskMapper).update(any());
        assertEquals(fixedDueAt, remindTask.getDueAt());

        // 普通非受控节点按策略走专用系统超时自动通过入口（不触发人工入口的 TASK_EXPIRED 拒绝）
        verify(taskActionSupport).autoApproveOverdueTask(any(), eq(normalApproveTask.getId()), anyString());

        // 受控写动作节点禁用 AUTO_APPROVE，强制走 expireAndRejectTask
        verify(taskActionSupport, never()).autoApproveOverdueTask(any(), eq(controlledApproveTask.getId()), anyString());
        verify(taskActionSupport).expireAndRejectTask(eq(controlledApproveTask.getId()), anyString());
        verify(taskActionSupport).expireAndRejectTask(eq(rejectTask.getId()), anyString());
    }

    /** 检查超时通知和催办冷却期。
     * @param cooling 是否处于冷却期
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void handleTimeoutTasks_overdueRemindRespectsRemindAtInterval(boolean cooling) {
        WfTaskEntity overdueRemindTask = overdueTask("node_remind");
        if (!cooling) {
            when(taskMapper.update(any())).thenReturn(1);
        }
        overdueRemindTask.setRemindAt(cooling ? OffsetDateTime.now().plusHours(24) : null);

        Page<WfTaskEntity> emptyRemindPage = new Page<>(1, 100);
        emptyRemindPage.setRecords(List.of());
        Page<WfTaskEntity> overduePage = new Page<>(1, 100);
        overduePage.setRecords(List.of(overdueRemindTask));
        when(taskMapper.selectPage(any(), any(LambdaQueryWrapper.class)))
                .thenReturn(emptyRemindPage, overduePage);

        UUID defId = UUID.randomUUID();
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setDefinitionId(defId);
        inst.setVersion(1);
        when(instanceMapper.selectById(any())).thenReturn(inst);

        WfDefinitionVersionEntity version = new WfDefinitionVersionEntity();
        version.setGraphJson("{}");
        when(versionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(version);
        when(workflowEngine.parseGraph("{}")).thenReturn(new WorkflowGraph(List.of(
                new WorkflowGraph.WorkflowNode("node_remind", "APPROVAL", "催办节点", Map.of(), Map.of("timeoutAction", "REMIND"))
        ), List.of()));

        JobContext ctx = new JobContext(
                UUID.randomUUID(), UUID.randomUUID(), "workflowTaskTimeoutJob", "workflowTaskTimeoutJob", "", 0, 1, "trace-2");
        JobResult res = job.handleTimeoutTasks(ctx);

        assertTrue(res.ok());
        if (cooling) {
            assertTrue(res.message().contains("催办 0"));
            verify(noticeSender, never()).send(any());
        } else {
            ArgumentCaptor<NoticeSendCommand> notice = ArgumentCaptor.forClass(NoticeSendCommand.class);
            verify(noticeSender).send(notice.capture());
            assertTrue(notice.getValue().title().startsWith("审批超时催办"));
            assertTrue(notice.getValue().content().contains("已超期"));
        }
    }

    @Test
    void handleTimeoutTasks_paginatesBeyondFirstPageWhenRemindTasksFillFirstPage() {
        List<WfTaskEntity> firstPageRemindTasks = new java.util.ArrayList<>();
        for (int i = 0; i < 100; i++) {
            WfTaskEntity t = overdueTask("node_remind");
            t.setRemindAt(OffsetDateTime.now().plusHours(12));
            firstPageRemindTasks.add(t);
        }
        WfTaskEntity secondPageApproveTask = overdueTask("node_approve");
        WfTaskEntity secondPageRejectTask = overdueTask("node_reject");

        Page<WfTaskEntity> emptyRemindPage = new Page<>(1, 100);
        emptyRemindPage.setRecords(List.of());
        Page<WfTaskEntity> overduePage1 = new Page<>(1, 100);
        overduePage1.setRecords(firstPageRemindTasks);
        Page<WfTaskEntity> overduePage2 = new Page<>(1, 100);
        overduePage2.setRecords(List.of(secondPageApproveTask, secondPageRejectTask));
        when(taskMapper.selectPage(any(), any(LambdaQueryWrapper.class)))
                .thenReturn(emptyRemindPage, overduePage1, overduePage2);

        UUID defId = UUID.randomUUID();
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setDefinitionId(defId);
        inst.setVersion(1);
        when(instanceMapper.selectById(any())).thenReturn(inst);

        WfDefinitionVersionEntity version = new WfDefinitionVersionEntity();
        version.setGraphJson("{}");
        when(versionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(version);
        when(workflowEngine.parseGraph("{}")).thenReturn(new WorkflowGraph(List.of(
                new WorkflowGraph.WorkflowNode("node_remind", "APPROVAL", "催办节点", Map.of(), Map.of("timeoutAction", "REMIND")),
                new WorkflowGraph.WorkflowNode("node_approve", "APPROVAL", "自动通过节点", Map.of(), Map.of("timeoutAction", "AUTO_APPROVE")),
                new WorkflowGraph.WorkflowNode("node_reject", "APPROVAL", "自动驳回节点", Map.of(), Map.of("timeoutAction", "AUTO_REJECT"))
        ), List.of()));
        when(taskActionSupport.expireAndRejectTask(any(), anyString())).thenReturn(true);

        JobContext ctx = new JobContext(
                UUID.randomUUID(), UUID.randomUUID(), "workflowTaskTimeoutJob", "workflowTaskTimeoutJob", "", 0, 1, "trace-3");
        JobResult res = job.handleTimeoutTasks(ctx);

        assertTrue(res.ok());
        assertTrue(res.message().contains("扫描超时任务 102 条"));
        assertTrue(res.message().contains("自动通过 1"));
        assertTrue(res.message().contains("自动驳回 1"));
        verify(taskActionSupport).autoApproveOverdueTask(any(), eq(secondPageApproveTask.getId()), anyString());
        verify(taskActionSupport).expireAndRejectTask(eq(secondPageRejectTask.getId()), anyString());
    }

    @Test
    void handleTimeoutTasks_resumesFromCursorAcrossRunsWhenBacklogExceeds5000() {
        List<Page<WfTaskEntity>> pages = new java.util.ArrayList<>();
        // 第 1 轮：催办为空 + 50 页各 100 条 REMIND（共 5000 条）触达单轮上限
        Page<WfTaskEntity> emptyRemindPage = new Page<>(1, 100);
        emptyRemindPage.setRecords(List.of());
        pages.add(emptyRemindPage);
        UUID lastIdOf5000 = null;
        for (int p = 0; p < 50; p++) {
            List<WfTaskEntity> batch = new java.util.ArrayList<>();
            for (int i = 0; i < 100; i++) {
                WfTaskEntity t = overdueTask("node_remind");
                t.setRemindAt(OffsetDateTime.now().plusHours(12));
                batch.add(t);
                lastIdOf5000 = t.getId();
            }
            Page<WfTaskEntity> page = new Page<>(1, 100);
            page.setRecords(batch);
            pages.add(page);
        }
        // 第 2 轮：催办为空 + 从断点游标继续返回第 5001 条 AUTO_APPROVE 任务
        pages.add(emptyRemindPage);
        WfTaskEntity task5001 = overdueTask("node_approve");
        Page<WfTaskEntity> run2OverduePage = new Page<>(1, 100);
        run2OverduePage.setRecords(List.of(task5001));
        pages.add(run2OverduePage);

        java.util.concurrent.atomic.AtomicInteger callIdx = new java.util.concurrent.atomic.AtomicInteger(0);
        java.util.List<LambdaQueryWrapper<WfTaskEntity>> capturedWrappers = new java.util.ArrayList<>();
        when(taskMapper.selectPage(any(), any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            @SuppressWarnings("unchecked")
            LambdaQueryWrapper<WfTaskEntity> wrapper = inv.getArgument(1);
            capturedWrappers.add(wrapper);
            int idx = callIdx.getAndIncrement();
            return idx < pages.size() ? pages.get(idx) : emptyRemindPage;
        });

        UUID defId = UUID.randomUUID();
        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setDefinitionId(defId);
        inst.setVersion(1);
        when(instanceMapper.selectById(any())).thenReturn(inst);

        WfDefinitionVersionEntity version = new WfDefinitionVersionEntity();
        version.setGraphJson("{}");
        when(versionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(version);
        when(workflowEngine.parseGraph("{}")).thenReturn(new WorkflowGraph(List.of(
                new WorkflowGraph.WorkflowNode("node_remind", "APPROVAL", "催办节点", Map.of(), Map.of("timeoutAction", "REMIND")),
                new WorkflowGraph.WorkflowNode("node_approve", "APPROVAL", "自动通过节点", Map.of(), Map.of("timeoutAction", "AUTO_APPROVE"))
        ), List.of()));

        JobContext ctx = new JobContext(
                UUID.randomUUID(), UUID.randomUUID(), "workflowTaskTimeoutJob", "workflowTaskTimeoutJob", "", 0, 1, "trace-4");
        JobResult run1 = job.handleTimeoutTasks(ctx);
        assertTrue(run1.ok());
        assertTrue(run1.message().contains("扫描超时任务 5000 条"));

        JobResult run2 = job.handleTimeoutTasks(ctx);
        assertTrue(run2.ok());
        assertTrue(run2.message().contains("扫描超时任务 1 条"));
        assertTrue(run2.message().contains("自动通过 1"));
        verify(taskActionSupport).autoApproveOverdueTask(any(), eq(task5001.getId()), anyString());

        // 确认第 2 轮 overdue 查询带入了第 5000 条任务 ID 作为游标（索引 52：1 empty + 50 overdue + 1 empty + 1 run2 overdue）
        LambdaQueryWrapper<WfTaskEntity> run2OverdueQuery = capturedWrappers.get(52);
        String sqlSegment = run2OverdueQuery.getSqlSegment();
        assertTrue(run2OverdueQuery.getParamNameValuePairs().containsValue(lastIdOf5000),
                "sqlSegment=" + sqlSegment + ", params=" + run2OverdueQuery.getParamNameValuePairs()
                        + ", expectedCursor=" + lastIdOf5000 + ", totalCaptured=" + capturedWrappers.size());
    }

    @Test
    void handleTimeoutTasks_exactPageBoundaryOf100RemindTasksDoesNotWrapRepeatedly() {
        List<WfTaskEntity> exact100RemindTasks = new java.util.ArrayList<>();
        for (int i = 0; i < 100; i++) {
            WfTaskEntity t = overdueTask("node_remind");
            t.setRemindAt(OffsetDateTime.now().plusHours(12));
            exact100RemindTasks.add(t);
        }
        Page<WfTaskEntity> emptyPage = new Page<>(1, 100);
        emptyPage.setRecords(List.of());
        Page<WfTaskEntity> fullPage = new Page<>(1, 100);
        fullPage.setRecords(exact100RemindTasks);

        // 第 1 次查询 remind 为空；第 2 次查询 overdue 返回满页 100 条；第 3 次查询 > lastId 返回空后应立即结束，绝不回卷重扫
        when(taskMapper.selectPage(any(), any(LambdaQueryWrapper.class)))
                .thenReturn(emptyPage, fullPage, emptyPage);

        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setDefinitionId(UUID.randomUUID());
        inst.setVersion(1);
        when(instanceMapper.selectById(any())).thenReturn(inst);

        WfDefinitionVersionEntity version = new WfDefinitionVersionEntity();
        version.setGraphJson("{}");
        when(versionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(version);
        when(workflowEngine.parseGraph("{}")).thenReturn(new WorkflowGraph(List.of(
                new WorkflowGraph.WorkflowNode("node_remind", "APPROVAL", "催办节点", Map.of(), Map.of("timeoutAction", "REMIND"))
        ), List.of()));

        JobContext ctx = new JobContext(
                UUID.randomUUID(), UUID.randomUUID(), "workflowTaskTimeoutJob", "workflowTaskTimeoutJob", "", 0, 1, "trace-wf05");
        JobResult res = job.handleTimeoutTasks(ctx);

        assertTrue(res.ok());
        assertTrue(res.message().contains("扫描超时任务 100 条"), "实测摘要: " + res.message());
        // 仅查询 3 次：remind(1) + overdue 第 1 页(1) + overdue 第 2 页空页终止(1)
        verify(taskMapper, times(3)).selectPage(any(), any(LambdaQueryWrapper.class));
    }

    /** 等待实例锁时已转人工的旧调度应跳过，不能上报为成功通过或调度失败。 */
    @Test
    void ignoresStaleAutoApprovalAfterHandoff() {
        WfTaskEntity task = stubOverdueAutoApproveScan();
        // 该任务已处理或已失效
        doThrow(BusinessException.of(WorkflowErrorCode.TASK_ALREADY_HANDLED_CONFLICT))
                .when(taskActionSupport).autoApproveOverdueTask(any(), eq(task.getId()), anyString());
        JobResult result = job.handleTimeoutTasks(new JobContext(UUID.randomUUID(), UUID.randomUUID(),
                "workflowTaskTimeoutJob", "workflowTaskTimeoutJob", "", 0, 1, "trace-stale"));
        assertTrue(result.ok());
        assertTrue(result.message().contains("自动通过 0"));
        assertTrue(result.message().contains("失败 0"));
        verify(taskMapper, never()).update(any());
        verify(noticeSender, never()).send(any());
    }

    /**
     * 模拟扫描到一条配置了超时自动通过的审批任务。
     *
     * @return 调度读取的任务快照
     */
    private WfTaskEntity stubOverdueAutoApproveScan() {
        WfTaskEntity blockedTask = overdueTask("node_approve");
        Page<WfTaskEntity> emptyRemindPage = new Page<>(1, 100);
        emptyRemindPage.setRecords(List.of());
        Page<WfTaskEntity> overduePage = new Page<>(1, 100);
        overduePage.setRecords(List.of(blockedTask));
        when(taskMapper.selectPage(any(), any(LambdaQueryWrapper.class)))
                .thenReturn(emptyRemindPage, overduePage);

        WfInstanceEntity inst = new WfInstanceEntity();
        inst.setDefinitionId(UUID.randomUUID());
        inst.setVersion(1);
        when(instanceMapper.selectById(any())).thenReturn(inst);

        WfDefinitionVersionEntity version = new WfDefinitionVersionEntity();
        version.setGraphJson("{}");
        when(versionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(version);
        when(workflowEngine.parseGraph("{}")).thenReturn(new WorkflowGraph(List.of(
                new WorkflowGraph.WorkflowNode("node_approve", "APPROVAL", "审批节点", Map.of(), Map.of("timeoutAction", "AUTO_APPROVE"))
        ), List.of()));

        return blockedTask;
    }

    /** 仅实际接管成功时才通知并上报。
     * @param updated 接管条件更新影响行数
     */
    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void handleTimeoutTasks_autoApproveRequiredFieldFailureHandsOffToManualAndReportsJobFailure(int updated) {
        when(taskMapper.update(any())).thenReturn(updated);
        WfTaskEntity blockedTask = stubOverdueAutoApproveScan();

        // 审批意见必填
        doThrow(BusinessException.of(WorkflowErrorCode.FORM_FIELD_REQUIRED, "审批意见"))
                .when(taskActionSupport).autoApproveOverdueTask(any(), eq(blockedTask.getId()), anyString());

        JobContext ctx = new JobContext(
                UUID.randomUUID(), UUID.randomUUID(), "workflowTaskTimeoutJob", "workflowTaskTimeoutJob", "", 0, 1, "trace-wf03");
        JobResult res = job.handleTimeoutTasks(ctx);

        if (updated == 0) {
            verify(taskMapper).update(any());
            verify(noticeSender, never()).send(any());
            assertTrue(res.ok());
            assertTrue(res.message().contains("转人工接管 0"));
            return;
        }
        assertFalse(res.ok(), "存在表单校验失败转人工接管的任务时，调度结果必须反映异常");
        assertTrue(res.message().contains("转人工接管 1"), "实测摘要: " + res.message());
        assertTrue(res.message().contains("失败 1"), "实测摘要: " + res.message());
        // 必须清除 dueAt 防止无限重试与人工死锁，并发送人工接管站内通知
        verify(taskMapper).update(any());
        verify(noticeSender).send(any());
    }

    /** 同一份扫描结果只允许成功抢占提醒时间的调度发信，无截止时间时使用普通文案。 */
    @Test
    void sendsOnlyOnceForStaleReminderSnapshot() {
        WfTaskEntity task = overdueTask("node_remind");
        task.setDueAt(null);
        task.setRemindAt(OffsetDateTime.now().minusMinutes(5));
        Page<WfTaskEntity> page = new Page<>(1, 100);
        page.setRecords(List.of(task));
        Page<WfTaskEntity> empty = new Page<>(1, 100);
        when(taskMapper.selectPage(any(), any(LambdaQueryWrapper.class))).thenReturn(page, empty, page, empty);
        when(taskMapper.update(any())).thenReturn(1, 0);
        JobContext ctx = new JobContext(UUID.randomUUID(), UUID.randomUUID(),
                "workflowTaskTimeoutJob", "workflowTaskTimeoutJob", "", 0, 1, "trace-repeat");

        assertTrue(job.handleTimeoutTasks(ctx).message().contains("催办 1"));
        assertTrue(job.handleTimeoutTasks(ctx).message().contains("催办 0"));
        ArgumentCaptor<NoticeSendCommand> notice = ArgumentCaptor.forClass(NoticeSendCommand.class);
        verify(noticeSender).send(notice.capture());
        assertTrue(notice.getValue().title().startsWith("审批催办"));
        assertTrue(notice.getValue().content().contains("待办理"));
    }

    /** 通知接口抛错时恢复原提醒时间，避免失败后等待一整天。 */
    @Test
    void releasesReminderOnSendException() {
        WfTaskEntity task = overdueTask("node_remind");
        task.setDueAt(null);
        task.setRemindAt(OffsetDateTime.now().minusMinutes(5));
        Page<WfTaskEntity> page = new Page<>(1, 100);
        page.setRecords(List.of(task));
        when(taskMapper.selectPage(any(), any(LambdaQueryWrapper.class))).thenReturn(page, new Page<>(1, 100));
        when(taskMapper.update(any())).thenReturn(1);
        doThrow(new IllegalStateException("模拟通知失败")).when(noticeSender).send(any());
        JobResult result = job.handleTimeoutTasks(new JobContext(UUID.randomUUID(), UUID.randomUUID(),
                "workflowTaskTimeoutJob", "workflowTaskTimeoutJob", "", 0, 1, "trace-release"));
        assertFalse(result.ok());
        assertTrue(result.message().contains("催办 0"));
        verify(taskMapper, times(2)).update(any());
    }

    private WfTaskEntity overdueTask(String nodeId) {
        WfTaskEntity task = new WfTaskEntity();
        task.setId(UUID.randomUUID());
        task.setInstanceId(UUID.randomUUID());
        task.setTenantId("default");
        task.setAssigneeId("user-1");
        task.setNodeId(nodeId);
        task.setNodeName("审批节点");
        task.setFlowName("订单变更流程");
        task.setInstanceTitle("订单变更审批");
        task.setDueAt(OffsetDateTime.now().minusHours(2));
        return task;
    }
}
