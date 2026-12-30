package com.cudx.cloud.workflow.job;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.job.model.JobContext;
import com.cudx.cloud.api.job.model.JobResult;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import com.cudx.cloud.workflow.entity.WfOutboxEventEntity;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import com.cudx.cloud.workflow.mapper.WfControlledActionMapper;
import com.cudx.cloud.workflow.mapper.WfOutboxEventMapper;
import com.cudx.cloud.workflow.controlledaction.WorkflowControlledActionCoordinator;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.type.ObjectTypeHandler;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link WorkflowControlledActionRecoveryJob} 单元测试：验证仅筛选仍停留在 WAITING_ACTION 的已回写动作进行补偿续跑。
 */
@ExtendWith(MockitoExtension.class)
class WorkflowControlledActionRecoveryJobTest {

    @Mock
    private WfControlledActionMapper actionMapper;

    @Mock
    private WfOutboxEventMapper outboxMapper;

    @Mock
    private WorkflowControlledActionCoordinator coordinator;

    private WorkflowControlledActionRecoveryJob job;

    @BeforeAll
    static void initTableInfo() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.getTypeHandlerRegistry().register(UUID.class, ObjectTypeHandler.class);
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(configuration, "");
        TableInfoHelper.initTableInfo(assistant, WfControlledActionEntity.class);
        TableInfoHelper.initTableInfo(assistant, WfOutboxEventEntity.class);
    }

    @BeforeEach
    void setUp() {
        job = new WorkflowControlledActionRecoveryJob(actionMapper, outboxMapper, coordinator);
    }

    @Test
    @DisplayName("补偿续跑步骤仅查询仍停留在 WAITING_ACTION 的已回写动作，不受历史已完结动作占位影响")
    void recoverControlledActions_queriesOnlyPendingWaitingActionResumeIds() {
        Page<WfControlledActionEntity> emptyActionPage = new Page<>(1, 50);
        emptyActionPage.setRecords(List.of());
        Page<WfOutboxEventEntity> emptyOutboxPage = new Page<>(1, 50);
        emptyOutboxPage.setRecords(List.of());

        when(actionMapper.selectPage(any(), any(LambdaQueryWrapper.class))).thenReturn(emptyActionPage);
        when(outboxMapper.selectPage(any(), any(LambdaQueryWrapper.class))).thenReturn(emptyOutboxPage);

        UUID targetActionId = UUID.randomUUID();
        when(actionMapper.selectPendingResumeActionIds(50)).thenReturn(List.of(targetActionId));

        JobContext ctx = new JobContext(
                UUID.randomUUID(), UUID.randomUUID(), "workflowControlledActionRecoveryJob",
                "workflowControlledActionRecoveryJob", "", 0, 1, "trace-recover-1");
        JobResult res = job.runRecovery(ctx);

        assertTrue(res.ok());
        assertTrue(res.message().contains("续跑检查 1"));
        verify(actionMapper).selectPendingResumeActionIds(50);
        verify(coordinator).resumeActionIfWritebackDone(eq(targetActionId));
    }

    @Test
    @DisplayName("Outbox 续跑遇到监听器结果待核实时温和延后而不扣减重试次数")
    void runRecovery_defersOutboxWithoutConsumingRetryQuotaWhenWaitingListenerReconciliation() {
        Page<WfControlledActionEntity> emptyActionPage = new Page<>(1, 50);
        emptyActionPage.setRecords(List.of());
        UUID outboxId = UUID.randomUUID();
        WfOutboxEventEntity pending = new WfOutboxEventEntity();
        pending.setId(outboxId);
        Page<WfOutboxEventEntity> outboxPage = new Page<>(1, 50);
        outboxPage.setRecords(List.of(pending));

        when(actionMapper.selectPage(any(), any(LambdaQueryWrapper.class))).thenReturn(emptyActionPage);
        when(outboxMapper.selectPage(any(), any(LambdaQueryWrapper.class))).thenReturn(outboxPage);
        when(actionMapper.selectPendingResumeActionIds(50)).thenReturn(List.of());
        when(coordinator.processOutboxEvent(outboxId))
                .thenThrow(BusinessException.of(WorkflowErrorCode.LISTENER_EXECUTION_OUTCOME_UNCERTAIN, "evt-uncertain-1"));

        JobContext ctx = new JobContext(
                UUID.randomUUID(), UUID.randomUUID(), "workflowControlledActionRecoveryJob",
                "workflowControlledActionRecoveryJob", "", 0, 1, "trace-recover-defer");
        JobResult res = job.runRecovery(ctx);

        assertTrue(res.ok());
        verify(coordinator).deferOutboxForReconciliation(eq(outboxId), anyString());
        verify(coordinator, never()).recordOutboxFailure(eq(outboxId), anyString());
    }
}
