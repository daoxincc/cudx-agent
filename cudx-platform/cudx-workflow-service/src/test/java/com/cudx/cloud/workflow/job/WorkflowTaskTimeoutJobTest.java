package com.cudx.cloud.workflow.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.job.model.JobContext;
import com.cudx.cloud.api.job.model.JobResult;
import com.cudx.cloud.api.notify.NoticeSender;
import com.cudx.cloud.api.workflow.enums.TaskHandleAction;
import com.cudx.cloud.workflow.dto.HandleTaskRequest;
import com.cudx.cloud.workflow.engine.WorkflowEngine;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfTaskEntity;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfTaskMapper;
import com.cudx.cloud.workflow.service.WorkflowRuntimeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link WorkflowTaskTimeoutJob} 审批超时自动催办、自动通过与自动驳回单元测试。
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
    private WorkflowRuntimeService runtimeService;

    @Mock
    private NoticeSender noticeSender;

    private WorkflowTaskTimeoutJob job;

    @BeforeEach
    void setUp() {
        job = new WorkflowTaskTimeoutJob(
                taskMapper, instanceMapper, versionMapper, workflowEngine, runtimeService, noticeSender);
    }

    @Test
    void handleTimeoutTasks_executesRemindAutoApproveAndAutoReject() {
        WfTaskEntity remindTask = overdueTask("node_remind");
        WfTaskEntity approveTask = overdueTask("node_approve");
        WfTaskEntity rejectTask = overdueTask("node_reject");

        Page<WfTaskEntity> page = new Page<>(1, 100);
        page.setRecords(List.of(remindTask, approveTask, rejectTask));
        when(taskMapper.selectPage(any(), any(LambdaQueryWrapper.class))).thenReturn(page);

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
                new WorkflowGraph.WorkflowNode("node_approve", "APPROVAL", "自动通过节点", Map.of(), Map.of("timeoutAction", "AUTO_APPROVE")),
                new WorkflowGraph.WorkflowNode("node_reject", "APPROVAL", "自动驳回节点", Map.of(), Map.of("timeoutAction", "AUTO_REJECT"))
        ), List.of());
        when(workflowEngine.parseGraph("{}")).thenReturn(graph);

        JobContext ctx = new JobContext(
                UUID.randomUUID(), UUID.randomUUID(), "workflowTaskTimeoutJob", "workflowTaskTimeoutJob", "", 0, 1, "trace-1");
        JobResult res = job.handleTimeoutTasks(ctx);

        assertTrue(res.ok());
        assertTrue(res.message().contains("催办 1"));
        assertTrue(res.message().contains("自动通过 1"));
        assertTrue(res.message().contains("自动驳回 1"));

        verify(noticeSender).send(any());
        verify(taskMapper).updateById(remindTask);

        ArgumentCaptor<HandleTaskRequest> approveCaptor = ArgumentCaptor.forClass(HandleTaskRequest.class);
        verify(runtimeService).handleTask(any(), eq(approveTask.getId()), approveCaptor.capture());
        assertEquals(TaskHandleAction.APPROVE, approveCaptor.getValue().action());

        ArgumentCaptor<HandleTaskRequest> rejectCaptor = ArgumentCaptor.forClass(HandleTaskRequest.class);
        verify(runtimeService).handleTask(any(), eq(rejectTask.getId()), rejectCaptor.capture());
        assertEquals(TaskHandleAction.REJECT, rejectCaptor.getValue().action());
    }

    private WfTaskEntity overdueTask(String nodeId) {
        WfTaskEntity task = new WfTaskEntity();
        task.setId(UUID.randomUUID());
        task.setInstanceId(UUID.randomUUID());
        task.setTenantId("default");
        task.setAssigneeId("user-1");
        task.setNodeId(nodeId);
        task.setNodeName("审批节点");
        task.setFlowName("报销流程");
        task.setInstanceTitle("差旅报销单");
        task.setDueAt(OffsetDateTime.now().minusHours(2));
        return task;
    }
}
