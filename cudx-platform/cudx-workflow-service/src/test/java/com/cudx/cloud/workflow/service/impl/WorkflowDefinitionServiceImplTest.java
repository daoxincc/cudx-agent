package com.cudx.cloud.workflow.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import org.apache.ibatis.type.ObjectTypeHandler;
import org.junit.jupiter.api.AfterEach;
import com.cudx.cloud.workflow.dto.PublishDefinitionRequest;
import com.cudx.cloud.workflow.dto.SaveDefinitionRequest;
import com.cudx.cloud.workflow.dto.SaveGraphRequest;
import com.cudx.cloud.workflow.dto.WorkflowPageQuery;
import com.cudx.cloud.workflow.engine.WorkflowEngine;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfDefinitionEntity;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import com.cudx.cloud.workflow.mapper.WfDefinitionMapper;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import com.cudx.cloud.workflow.mapper.typehandler.PgJsonbStringTypeHandler;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link WorkflowDefinitionServiceImpl} 流程定义管理、画布校验与版本发布单元测试。
 */
@ExtendWith(MockitoExtension.class)
class WorkflowDefinitionServiceImplTest {

    @Mock
    private WfDefinitionMapper definitionMapper;

    @Mock
    private WfDefinitionVersionMapper versionMapper;

    @Mock
    private WorkflowEngine workflowEngine;

    private WorkflowDefinitionServiceImpl service;

    @BeforeAll
    static void initTableInfo() {
        MybatisConfiguration config = new MybatisConfiguration();
        config.getTypeHandlerRegistry().register(UUID.class, ObjectTypeHandler.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), WfDefinitionEntity.class);
    }

    @BeforeEach
    void setUp() {
        service = new WorkflowDefinitionServiceImpl(definitionMapper, versionMapper, workflowEngine);
        UserContextHolder.set(sampleUser());
        lenient().when(definitionMapper.update(any())).thenReturn(1);
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
    }

    @Test
    void pageDefinitionsAndListPublished_returnExpectedResults() {
        WfDefinitionEntity entity = new WfDefinitionEntity();
        entity.setId(UUID.randomUUID());
        Page<WfDefinitionEntity> page = new Page<>(1, 10);
        page.setRecords(List.of(entity));
        page.setTotal(1L);
        when(definitionMapper.selectPage(any(), any(LambdaQueryWrapper.class))).thenReturn(page);

        PageResult<WfDefinitionEntity> res = service.pageDefinitions("tenant-1", new WorkflowPageQuery("报销", "published", 1, 10));
        assertEquals(1L, res.total());

        when(definitionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(entity));
        assertEquals(1, service.listPublished(null).size());
    }

    @Test
    void create_validatesCodeFormatAndUniqueness() {
        UserContext user = sampleUser();
        assertThrows(BusinessException.class, () -> service.create(user, null));
        assertThrows(BusinessException.class, () -> service.create(user, new SaveDefinitionRequest("bad code!", "名称", null, null, null, null)));

        when(definitionMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(1L);
        assertThrows(BusinessException.class, () -> service.create(user, new SaveDefinitionRequest("dup_flow", "名称", null, null, null, null)));

        when(definitionMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(0L);
        WfDefinitionEntity created = service.create(user, new SaveDefinitionRequest("expense_flow", "报销流程", "hybrid", "Wallet", "说明", null));
        assertNotNull(created.getId());
        assertEquals("HYBRID", created.getCategory());
        assertEquals("DRAFT", created.getStatus());
        // createdBy/updatedBy/createdAt/updatedAt 交由 MyBatis-Plus CudxAuditMetaObjectHandler 自动填充
        assertNull(created.getCreatedBy());
        verify(definitionMapper).insert(created);
    }

    @Test
    void pageDefinitionsAndGetById_failClosedWithoutAuthenticatedContext() {
        UserContextHolder.clear();
        UUID id = UUID.randomUUID();
        WfDefinitionEntity entity = new WfDefinitionEntity();
        entity.setId(id);
        entity.setTenantId("tenant-1");
        when(definitionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(entity);

        BusinessException ex = assertThrows(BusinessException.class, () -> service.getById("tenant-1", id));
        assertEquals(401, ex.getCode());

        Page<WfDefinitionEntity> emptyPage = new Page<>(1, 10);
        emptyPage.setRecords(List.of());
        when(definitionMapper.selectPage(any(), any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<?> wrapper = inv.getArgument(1);
            org.junit.jupiter.api.Assertions.assertTrue(wrapper.getSqlSegment().contains("1 = 0"));
            return emptyPage;
        });
        assertEquals(0, service.pageDefinitions("tenant-1", new WorkflowPageQuery(null, null, 1, 10)).records().size());
    }

    @Test
    void updateSaveGraphPublishToggleAndDelete_workEndToEnd() {
        UserContext user = sampleUser();
        UUID id = UUID.randomUUID();
        WfDefinitionEntity existing = new WfDefinitionEntity();
        existing.setId(id);
        existing.setTenantId("tenant-1");
        existing.setFlowCode("expense_flow");
        existing.setCurrentVersion(0);
        existing.setDraftGraph("{\"nodes\":[{\"id\":\"start_1\",\"type\":\"START\"}]}");
        when(definitionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(existing);

        // 更新
        WfDefinitionEntity updated = service.update(user, id, new SaveDefinitionRequest("expense_flow", "新版报销", "AI_PIPELINE", "Cpu", "新描述", null));
        assertEquals("AI_PIPELINE", updated.getCategory());

        // 保存草稿画布（允许仅含 START 节点）
        WorkflowGraph draftOnlyStart = new WorkflowGraph(
                List.of(new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of())),
                List.of()
        );
        when(workflowEngine.parseGraph(any())).thenReturn(draftOnlyStart);
        service.saveGraph(user, id, new SaveGraphRequest("{\"nodes\":[{\"id\":\"start_1\",\"type\":\"START\"}]}", "[]"));

        // 未发布前不能切换为 PUBLISHED
        assertThrows(BusinessException.class, () -> service.toggleStatus(user, id, "PUBLISHED"));
        assertThrows(BusinessException.class, () -> service.toggleStatus(user, id, "UNKNOWN"));

        // 发布新版本（需要完整 START -> END 图）
        WorkflowGraph publishableGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束", Map.of(), Map.of())
                ),
                List.of(new WorkflowGraph.WorkflowEdge("e1", "start_1", "end_1", null, ""))
        );
        when(workflowEngine.parseGraph(any())).thenReturn(publishableGraph);
        WfDefinitionEntity published = service.publish(user, id);
        assertEquals(1, published.getCurrentVersion());
        assertEquals("PUBLISHED", published.getStatus());
        verify(versionMapper).insert(any(WfDefinitionVersionEntity.class));

        // 禁用与逻辑删除
        WfDefinitionEntity disabled = service.toggleStatus(user, id, "DISABLED");
        assertEquals("DISABLED", disabled.getStatus());

        service.delete(user, id);
        verify(definitionMapper, org.mockito.Mockito.atLeastOnce()).update(any(LambdaUpdateWrapper.class));
        verify(definitionMapper, org.mockito.Mockito.never()).updateById(any(WfDefinitionEntity.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void saveGraph_onlyUpdatesDraftColumnsWithoutOverwritingStatusOrVersion() {
        UserContext user = sampleUser();
        UUID id = UUID.randomUUID();
        WfDefinitionEntity existing = new WfDefinitionEntity();
        existing.setId(id);
        existing.setTenantId("tenant-1");
        existing.setStatus("DRAFT");
        existing.setCurrentVersion(0);
        when(definitionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(existing);
        when(workflowEngine.parseGraph(any())).thenReturn(new WorkflowGraph(
                List.of(new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of())),
                List.of()
        ));

        service.saveGraph(user, id, new SaveGraphRequest("{\"nodes\":[{\"id\":\"start_1\",\"type\":\"START\"}]}", "[]"));

        org.mockito.ArgumentCaptor<LambdaUpdateWrapper<WfDefinitionEntity>> captor =
                org.mockito.ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(definitionMapper).update(captor.capture());
        verify(definitionMapper, org.mockito.Mockito.never()).updateById(any(WfDefinitionEntity.class));
        String sqlSet = captor.getValue().getSqlSet();
        org.junit.jupiter.api.Assertions.assertTrue(sqlSet.contains("draft_graph"));
        org.junit.jupiter.api.Assertions.assertTrue(sqlSet.contains("typeHandler=" + PgJsonbStringTypeHandler.class.getName()));
        org.junit.jupiter.api.Assertions.assertFalse(sqlSet.contains("status"));
        org.junit.jupiter.api.Assertions.assertFalse(sqlSet.contains("current_version"));
    }

    @Test
    void publish_rejectsInvalidGraphConfigurations() {
        UserContext user = sampleUser();
        UUID id = UUID.randomUUID();
        WfDefinitionEntity existing = new WfDefinitionEntity();
        existing.setId(id);
        existing.setTenantId("tenant-1");
        existing.setFlowCode("check_flow");
        existing.setCurrentVersion(0);
        existing.setDraftGraph("{}");
        when(definitionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(existing);

        // 1. 缺少 END 节点
        when(workflowEngine.parseGraph(any())).thenReturn(new WorkflowGraph(
                List.of(new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of())),
                List.of()
        ));
        BusinessException noEndEx = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.graph_end_node_required", noEndEx.getMessageCode());

        // 2. 条件节点存在未接线分支
        WorkflowGraph unconnectedCondGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("cond_1", "CONDITION", "金额判断", Map.of(), Map.of(
                                "branches", List.of(
                                        Map.of("id", "high", "label", "高额", "expression", "start.amount", "operator", "GTE", "value", "1000"),
                                        Map.of("id", "default", "label", "默认", "isDefault", true)
                                )
                        )),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start_1", "cond_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "cond_1", "end_1", "high", "")
                )
        );
        when(workflowEngine.parseGraph(any())).thenReturn(unconnectedCondGraph);
        BusinessException condEx = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.graph_condition_branch_unconnected", condEx.getMessageCode());

        // 3. 并行 ALL 汇聚存在不可达上游入边
        WorkflowGraph unreachableJoinGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("orphan_1", "APPROVAL", "孤立审批", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("join_1", "PARALLEL", "全量汇聚", Map.of(), Map.of(
                                "mode", "JOIN", "joinStrategy", "ALL"
                        )),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start_1", "join_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "orphan_1", "join_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e3", "join_1", "end_1", null, "")
                )
        );
        when(workflowEngine.parseGraph(any())).thenReturn(unreachableJoinGraph);
        BusinessException joinEx = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.graph_join_incoming_unreachable", joinEx.getMessageCode());

        // 4. 画布存在孤立 END，但 START 连向不存在节点（END 不可达）
        WorkflowGraph isolatedEndGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "孤立结束", Map.of(), Map.of())
                ),
                List.of(new WorkflowGraph.WorkflowEdge("e1", "start_1", "ghost_node", null, ""))
        );
        when(workflowEngine.parseGraph(any())).thenReturn(isolatedEndGraph);
        BusinessException isolatedEndEx = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.graph_end_node_required", isolatedEndEx.getMessageCode());

        // 5. END 可达，但存在另一条出边指向不存在的目标节点
        WorkflowGraph missingTargetEdgeGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start_1", "end_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "start_1", "ghost_node", null, "")
                )
        );
        when(workflowEngine.parseGraph(any())).thenReturn(missingTargetEdgeGraph);
        BusinessException missingTargetEx = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.graph_edge_target_missing", missingTargetEx.getMessageCode());

        // 6. 包含审批回路（条件 -> 审批 -> 回到同一条件）被 DAG 环检测拦截
        WorkflowGraph cyclicApprovalGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("cond_1", "CONDITION", "条件判断", Map.of(), Map.of(
                                "branches", List.of(
                                        Map.of("id", "loop", "label", "继续审批", "expression", "start.retry", "operator", "EQ", "value", "true"),
                                        Map.of("id", "done", "label", "结束", "isDefault", true)
                                )
                        )),
                        new WorkflowGraph.WorkflowNode("approve_1", "APPROVAL", "复审节点", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start_1", "cond_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "cond_1", "approve_1", "loop", ""),
                        new WorkflowGraph.WorkflowEdge("e3", "approve_1", "cond_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e4", "cond_1", "end_1", "done", "")
                )
        );
        when(workflowEngine.parseGraph(any())).thenReturn(cyclicApprovalGraph);
        BusinessException cycleEx = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.graph_cycle_detected", cycleEx.getMessageCode());
    }

    @Test
    void publish_rejectsMutuallyExclusiveConditionBranchesIntoAllJoinAndAllowsMergedPath() {
        UserContext user = sampleUser();
        UUID id = UUID.randomUUID();
        WfDefinitionEntity existing = new WfDefinitionEntity();
        existing.setId(id);
        existing.setTenantId("tenant-1");
        existing.setFlowCode("mutually_exclusive_join");
        existing.setCurrentVersion(0);
        existing.setDraftGraph("{}");
        when(definitionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(existing);

        // 互斥审批路径直接汇入 JOIN(ALL)：ApprA1 与 ApprA2 互斥，必然卡死在 2/3，发布必须拦截
        WorkflowGraph exclusiveGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("fork_1", "PARALLEL", "分叉", Map.of(), Map.of("mode", "FORK")),
                        new WorkflowGraph.WorkflowNode("cond_1", "CONDITION", "条件分流", Map.of(), Map.of(
                                "branches", List.of(
                                        Map.of("id", "b1", "label", "分支1", "expression", "start.amount", "operator", "GTE", "value", "1000"),
                                        Map.of("id", "b2", "label", "分支2", "isDefault", true)
                                )
                        )),
                        new WorkflowGraph.WorkflowNode("appr_a1", "APPROVAL", "审批A1", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("appr_a2", "APPROVAL", "审批A2", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("appr_b", "APPROVAL", "审批B", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("join_all", "PARALLEL", "全量汇聚", Map.of(), Map.of(
                                "mode", "JOIN", "joinStrategy", "ALL"
                        )),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start_1", "fork_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "fork_1", "cond_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e3", "fork_1", "appr_b", null, ""),
                        new WorkflowGraph.WorkflowEdge("e4", "cond_1", "appr_a1", "b1", ""),
                        new WorkflowGraph.WorkflowEdge("e5", "cond_1", "appr_a2", "b2", ""),
                        new WorkflowGraph.WorkflowEdge("e6", "appr_a1", "join_all", null, ""),
                        new WorkflowGraph.WorkflowEdge("e7", "appr_a2", "join_all", null, ""),
                        new WorkflowGraph.WorkflowEdge("e8", "appr_b", "join_all", null, ""),
                        new WorkflowGraph.WorkflowEdge("e9", "join_all", "end_1", null, "")
                )
        );
        when(workflowEngine.parseGraph(any())).thenReturn(exclusiveGraph);
        BusinessException ex = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.graph_join_mutually_exclusive_branches", ex.getMessageCode());

        // 正确画法：先通过 JOIN(ANY) 合并互斥审批分支，再接入 JOIN(ALL)，应允许正常发布
        WorkflowGraph mergedGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("fork_1", "PARALLEL", "分叉", Map.of(), Map.of("mode", "FORK")),
                        new WorkflowGraph.WorkflowNode("cond_1", "CONDITION", "条件分流", Map.of(), Map.of(
                                "branches", List.of(
                                        Map.of("id", "b1", "label", "分支1", "expression", "start.amount", "operator", "GTE", "value", "1000"),
                                        Map.of("id", "b2", "label", "分支2", "isDefault", true)
                                )
                        )),
                        new WorkflowGraph.WorkflowNode("appr_a1", "APPROVAL", "审批A1", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("appr_a2", "APPROVAL", "审批A2", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("join_any", "PARALLEL", "条件合流", Map.of(), Map.of(
                                "mode", "JOIN", "joinStrategy", "ANY"
                        )),
                        new WorkflowGraph.WorkflowNode("appr_b", "APPROVAL", "审批B", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("join_all", "PARALLEL", "全量汇聚", Map.of(), Map.of(
                                "mode", "JOIN", "joinStrategy", "ALL"
                        )),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start_1", "fork_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "fork_1", "cond_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e3", "fork_1", "appr_b", null, ""),
                        new WorkflowGraph.WorkflowEdge("e4", "cond_1", "appr_a1", "b1", ""),
                        new WorkflowGraph.WorkflowEdge("e5", "cond_1", "appr_a2", "b2", ""),
                        new WorkflowGraph.WorkflowEdge("e6", "appr_a1", "join_any", null, ""),
                        new WorkflowGraph.WorkflowEdge("e7", "appr_a2", "join_any", null, ""),
                        new WorkflowGraph.WorkflowEdge("e8", "join_any", "join_all", null, ""),
                        new WorkflowGraph.WorkflowEdge("e9", "appr_b", "join_all", null, ""),
                        new WorkflowGraph.WorkflowEdge("e10", "join_all", "end_1", null, "")
                )
        );
        when(workflowEngine.parseGraph(any())).thenReturn(mergedGraph);
        WfDefinitionEntity published = service.publish(user, id);
        assertEquals("PUBLISHED", published.getStatus());
        assertEquals(1, published.getCurrentVersion());
    }

    @Test
    @SuppressWarnings("unchecked")
    void publish_rejectsThreeWayPairwiseOverlappingButGloballyDisjointJoinAll() {
        UUID id = UUID.randomUUID();
        UserContext user = sampleUser();
        WfDefinitionEntity entity = new WfDefinitionEntity();
        entity.setId(id);
        entity.setTenantId("tenant-1");
        entity.setStatus("DRAFT");
        entity.setCurrentVersion(0);
        entity.setDraftGraph("{}");
        entity.setDraftForm("[]");

        when(definitionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(entity);

        // 条件 3 个出口分别触发 A+B、B+C、A+C：两两交集非空，但任意单个出口都无法集齐 A、B、C
        WorkflowGraph threeWayDeadlockGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("cond_1", "CONDITION", "三路条件", Map.of(), Map.of(
                                "branches", List.of(
                                        Map.of("id", "ab", "label", "触发A+B", "expression", "start.route", "operator", "EQ", "value", "ab"),
                                        Map.of("id", "bc", "label", "触发B+C", "expression", "start.route", "operator", "EQ", "value", "bc"),
                                        Map.of("id", "ac", "label", "触发A+C", "isDefault", true)
                                )
                        )),
                        new WorkflowGraph.WorkflowNode("node_a", "HTTP", "节点A", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("node_b", "HTTP", "节点B", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("node_c", "HTTP", "节点C", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("join_all", "PARALLEL", "全量汇聚", Map.of(), Map.of(
                                "mode", "JOIN", "joinStrategy", "ALL"
                        )),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start_1", "cond_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "cond_1", "node_a", "ab", ""),
                        new WorkflowGraph.WorkflowEdge("e3", "cond_1", "node_b", "ab", ""),
                        new WorkflowGraph.WorkflowEdge("e4", "cond_1", "node_b", "bc", ""),
                        new WorkflowGraph.WorkflowEdge("e5", "cond_1", "node_c", "bc", ""),
                        new WorkflowGraph.WorkflowEdge("e6", "cond_1", "node_a", "ac", ""),
                        new WorkflowGraph.WorkflowEdge("e7", "cond_1", "node_c", "ac", ""),
                        new WorkflowGraph.WorkflowEdge("e8", "node_a", "join_all", null, ""),
                        new WorkflowGraph.WorkflowEdge("e9", "node_b", "join_all", null, ""),
                        new WorkflowGraph.WorkflowEdge("e10", "node_c", "join_all", null, ""),
                        new WorkflowGraph.WorkflowEdge("e11", "join_all", "end_1", null, "")
                )
        );
        when(workflowEngine.parseGraph(any())).thenReturn(threeWayDeadlockGraph);

        BusinessException ex = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.graph_join_mutually_exclusive_branches", ex.getMessageCode());
    }

    @Test
    @SuppressWarnings("unchecked")
    void publish_rejectsEndNodeWithOutgoingEdge() {
        UUID id = UUID.randomUUID();
        UserContext user = sampleUser();
        WfDefinitionEntity entity = new WfDefinitionEntity();
        entity.setId(id);
        entity.setTenantId("tenant-1");
        entity.setStatus("DRAFT");
        entity.setCurrentVersion(0);
        entity.setDraftGraph("{}");
        entity.setDraftForm("[]");

        when(definitionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(entity);

        WorkflowGraph endWithOutgoingGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束1", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("appr_1", "APPROVAL", "审批", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_2", "END", "结束2", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start_1", "end_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "end_1", "appr_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e3", "appr_1", "end_2", null, "")
                )
        );
        when(workflowEngine.parseGraph(any())).thenReturn(endWithOutgoingGraph);

        BusinessException ex = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.graph_end_node_outgoing_forbidden", ex.getMessageCode());
    }

    @Test
    @SuppressWarnings("unchecked")
    void publish_rejectsConcurrentFanInWithoutJoinButAllowsMutuallyExclusiveConditionMerge() {
        UUID id = UUID.randomUUID();
        UserContext user = sampleUser();
        WfDefinitionEntity entity = new WfDefinitionEntity();
        entity.setId(id);
        entity.setTenantId("tenant-1");
        entity.setStatus("DRAFT");
        entity.setCurrentVersion(0);
        entity.setDraftGraph("{}");
        entity.setDraftForm("[]");

        when(definitionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(entity);

        // 1. 两条并行分支直接连入同一个 HTTP 节点，缺少显式 JOIN：拒绝发布
        WorkflowGraph concurrentHttpGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("fork_1", "PARALLEL", "分叉", Map.of(), Map.of("mode", "FORK")),
                        new WorkflowGraph.WorkflowNode("appr_a", "APPROVAL", "审批A", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("appr_b", "APPROVAL", "审批B", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("http_1", "HTTP", "回调接口", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start_1", "fork_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "fork_1", "appr_a", null, ""),
                        new WorkflowGraph.WorkflowEdge("e3", "fork_1", "appr_b", null, ""),
                        new WorkflowGraph.WorkflowEdge("e4", "appr_a", "http_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e5", "appr_b", "http_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e6", "http_1", "end_1", null, "")
                )
        );
        when(workflowEngine.parseGraph(any())).thenReturn(concurrentHttpGraph);
        BusinessException ex = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.graph_concurrent_fan_in_requires_join", ex.getMessageCode());

        // 2. 同一条件节点的互斥出口各自经过节点后合流到同一 HTTP 节点（单轮只会到达一条）：允许发布
        WorkflowGraph exclusiveMergeGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("cond_1", "CONDITION", "条件", Map.of(), Map.of(
                                "branches", List.of(
                                        Map.of("id", "yes", "label", "是", "expression", "start.flag", "operator", "EQ", "value", "true"),
                                        Map.of("id", "no", "label", "否", "isDefault", true)
                                )
                        )),
                        new WorkflowGraph.WorkflowNode("appr_a", "APPROVAL", "审批A", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("appr_b", "APPROVAL", "审批B", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("http_1", "HTTP", "回调接口", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start_1", "cond_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "cond_1", "appr_a", "yes", ""),
                        new WorkflowGraph.WorkflowEdge("e3", "cond_1", "appr_b", "no", ""),
                        new WorkflowGraph.WorkflowEdge("e4", "appr_a", "http_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e5", "appr_b", "http_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e6", "http_1", "end_1", null, "")
                )
        );
        when(workflowEngine.parseGraph(any())).thenReturn(exclusiveMergeGraph);
        WfDefinitionEntity published = service.publish(user, id);
        assertEquals("PUBLISHED", published.getStatus());

        // 3. 条件节点未配置 branches（空列表或缺失）：WF-41 延伸直接在条件分支校验阶段拒绝发布
        WorkflowGraph unconfiguredCondFanInGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("cond_1", "CONDITION", "空配置条件", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("http_1", "HTTP", "回调接口", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start_1", "cond_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "cond_1", "http_1", "branch_a", ""),
                        new WorkflowGraph.WorkflowEdge("e3", "cond_1", "http_1", "branch_b", ""),
                        new WorkflowGraph.WorkflowEdge("e4", "http_1", "end_1", null, "")
                )
        );
        when(workflowEngine.parseGraph(any())).thenReturn(unconfiguredCondFanInGraph);
        BusinessException unconfiguredEx = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.graph_condition_branches_required", unconfiguredEx.getMessageCode());

        // 4. 条件节点未配置 branches 且存在间接合流：同样被条件分支必填校验拒绝发布
        WorkflowGraph unconfiguredCondIndirectFanInGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("cond_1", "CONDITION", "空配置条件", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("appr_a", "APPROVAL", "审批A", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("appr_b", "APPROVAL", "审批B", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("http_1", "HTTP", "回调接口", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start_1", "cond_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "cond_1", "appr_a", "branch_a", ""),
                        new WorkflowGraph.WorkflowEdge("e3", "cond_1", "appr_b", "branch_b", ""),
                        new WorkflowGraph.WorkflowEdge("e4", "appr_a", "http_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e5", "appr_b", "http_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e6", "http_1", "end_1", null, "")
                )
        );
        when(workflowEngine.parseGraph(any())).thenReturn(unconfiguredCondIndirectFanInGraph);
        BusinessException indirectEx = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.graph_condition_branches_required", indirectEx.getMessageCode());

        // 5. 两条并行分支直连同一个 END 节点（无显式 JOIN）：禁止发布，避免重复触发完成监听器
        WorkflowGraph concurrentEndFanInGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("fork_1", "PARALLEL", "分叉", Map.of(), Map.of("mode", "FORK")),
                        new WorkflowGraph.WorkflowNode("appr_a", "APPROVAL", "审批A", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("appr_b", "APPROVAL", "审批B", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start_1", "fork_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "fork_1", "appr_a", null, ""),
                        new WorkflowGraph.WorkflowEdge("e3", "fork_1", "appr_b", null, ""),
                        new WorkflowGraph.WorkflowEdge("e4", "appr_a", "end_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e5", "appr_b", "end_1", null, "")
                )
        );
        when(workflowEngine.parseGraph(any())).thenReturn(concurrentEndFanInGraph);
        BusinessException endFanInEx = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.graph_concurrent_fan_in_requires_join", endFanInEx.getMessageCode());
    }

    @Test
    @SuppressWarnings("unchecked")
    void publish_shouldValidateConditionBranchParams_WF34() {
        UserContext user = sampleUser();
        UUID id = UUID.randomUUID();
        WfDefinitionEntity existing = new WfDefinitionEntity();
        existing.setId(id);
        existing.setTenantId("tenant-1");
        existing.setCurrentVersion(0);
        existing.setDraftGraph("{}");
        existing.setDraftForm("[]");
        when(definitionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(existing);

        // 1. GTE 缺少比较值 -> 拒绝发布
        WorkflowGraph emptyGteGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("cond_1", "CONDITION", "条件", Map.of(), Map.of(
                                "branches", List.of(
                                        Map.of("id", "b1", "label", "大额", "expression", "start.amount", "operator", "GTE", "value", ""),
                                        Map.of("id", "b_def", "label", "默认", "isDefault", true)
                                )
                        )),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束1", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_2", "END", "结束2", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start_1", "cond_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "cond_1", "end_1", "b1", ""),
                        new WorkflowGraph.WorkflowEdge("e3", "cond_1", "end_2", "b_def", "")
                )
        );
        when(workflowEngine.parseGraph(any())).thenReturn(emptyGteGraph);
        BusinessException gteEx = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.graph_condition_branch_value_required", gteEx.getMessageCode());

        // 2. CONTAINS 缺少比较值 -> 拒绝发布
        WorkflowGraph emptyContainsGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("cond_1", "CONDITION", "条件", Map.of(), Map.of(
                                "branches", List.of(
                                        Map.of("id", "b1", "label", "包含", "expression", "start.note", "operator", "CONTAINS", "value", "   "),
                                        Map.of("id", "b_def", "label", "默认", "isDefault", true)
                                )
                        )),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束1", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_2", "END", "结束2", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start_1", "cond_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "cond_1", "end_1", "b1", ""),
                        new WorkflowGraph.WorkflowEdge("e3", "cond_1", "end_2", "b_def", "")
                )
        );
        when(workflowEngine.parseGraph(any())).thenReturn(emptyContainsGraph);
        BusinessException containsEx = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.graph_condition_branch_value_required", containsEx.getMessageCode());

        // 3. 变量路径为空 -> 拒绝发布
        WorkflowGraph emptyExprGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("cond_1", "CONDITION", "条件", Map.of(), Map.of(
                                "branches", List.of(
                                        Map.of("id", "b1", "label", "非空", "expression", "  ", "operator", "NOT_EMPTY", "value", ""),
                                        Map.of("id", "b_def", "label", "默认", "isDefault", true)
                                )
                        )),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束1", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_2", "END", "结束2", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start_1", "cond_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "cond_1", "end_1", "b1", ""),
                        new WorkflowGraph.WorkflowEdge("e3", "cond_1", "end_2", "b_def", "")
                )
        );
        when(workflowEngine.parseGraph(any())).thenReturn(emptyExprGraph);
        BusinessException exprEx = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.graph_condition_branch_expression_required", exprEx.getMessageCode());

        // 4. NOT_EMPTY / EMPTY 单参数运算符比较值为空 -> 允许发布
        WorkflowGraph unaryOpGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("cond_1", "CONDITION", "条件", Map.of(), Map.of(
                                "branches", List.of(
                                        Map.of("id", "b1", "label", "非空", "expression", "start.note", "operator", "NOT_EMPTY", "value", ""),
                                        Map.of("id", "b2", "label", "为空", "expression", "start.remark", "operator", "EMPTY", "value", ""),
                                        Map.of("id", "b_def", "label", "默认", "isDefault", true)
                                )
                        )),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束1", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_2", "END", "结束2", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_3", "END", "结束3", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start_1", "cond_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "cond_1", "end_1", "b1", ""),
                        new WorkflowGraph.WorkflowEdge("e3", "cond_1", "end_2", "b2", ""),
                        new WorkflowGraph.WorkflowEdge("e4", "cond_1", "end_3", "b_def", "")
                )
        );
        when(workflowEngine.parseGraph(any())).thenReturn(unaryOpGraph);
        WfDefinitionEntity published = service.publish(user, id);
        assertEquals(1, published.getCurrentVersion());
    }

    @Test
    @SuppressWarnings("unchecked")
    void publish_shouldRejectDuplicateBlankAndPaddedFormFieldKeys_WF35_WF36() {
        UserContext user = sampleUser();
        UUID id = UUID.randomUUID();
        WfDefinitionEntity existing = new WfDefinitionEntity();
        existing.setId(id);
        existing.setTenantId("tenant-1");
        existing.setCurrentVersion(0);
        existing.setDraftGraph("{}");
        when(definitionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(existing);
        WorkflowGraph simpleGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束", Map.of(), Map.of())
                ),
                List.of(new WorkflowGraph.WorkflowEdge("e1", "start_1", "end_1", null, ""))
        );
        when(workflowEngine.parseGraph(any())).thenReturn(simpleGraph);

        // WF-35: 跨分组重复字段标识
        existing.setDraftForm("""
                {"version":2,"items":[
                  {"id":"f1","widget":"INPUT","field":"codeA","label":"编码A"},
                  {"id":"s1","widget":"SECTION","label":"分组","children":[
                    {"id":"f2","widget":"INPUT","field":"codeA","label":"编码A副本"}
                  ]}
                ]}
                """);
        BusinessException dupEx = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.form_field_key_duplicate", dupEx.getMessageCode());

        // WF-36: 字段标识含首尾空白
        existing.setDraftForm("""
                {"version":2,"items":[
                  {"id":"f1","widget":"INPUT","field":" code ","label":"编码"}
                ]}
                """);
        BusinessException paddedEx = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.form_field_key_invalid", paddedEx.getMessageCode());

        // WF-36: 字段标识为空字符串
        existing.setDraftForm("""
                {"version":2,"items":[
                  {"id":"f1","widget":"INPUT","field":"","label":"未命名字段"}
                ]}
                """);
        BusinessException blankEx = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.form_field_key_required", blankEx.getMessageCode());
    }

    @Test
    @SuppressWarnings("unchecked")
    void saveAndPublish_shouldRejectStaleDraftRevisionOnConcurrentEdit_WF37() {
        UserContext userA = sampleUser();
        UUID orgId = UUID.randomUUID();
        UserContext userB = new UserContext(
                UUID.randomUUID().toString(), "bob", "tenant-1",
                Set.of("ADMIN"), Set.of("wf:def:manage"), true,
                orgId.toString(), "ORG_ROOT", DataScopeType.ALL, Set.of(orgId.toString())
        );
        UUID id = UUID.randomUUID();
        OffsetDateTime initialRev = OffsetDateTime.now().truncatedTo(ChronoUnit.MICROS).minusSeconds(10);
        WfDefinitionEntity existing = new WfDefinitionEntity();
        existing.setId(id);
        existing.setTenantId("tenant-1");
        existing.setCurrentVersion(0);
        existing.setDraftGraph("{}");
        existing.setDraftForm("{\"version\":2,\"items\":[]}");
        existing.setUpdatedAt(initialRev);
        when(definitionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(existing);

        WorkflowGraph simpleGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束", Map.of(), Map.of())
                ),
                List.of(new WorkflowGraph.WorkflowEdge("e1", "start_1", "end_1", null, ""))
        );
        when(workflowEngine.parseGraph(any())).thenReturn(simpleGraph);

        // 甲保存草稿，拿到甲的修订戳
        WfDefinitionEntity savedByA = service.saveGraph(userA, id, new SaveGraphRequest("{\"nodes\":[\"A\"]}", "[]", initialRev));
        OffsetDateTime revA = savedByA.getUpdatedAt();
        assertNotNull(revA);

        // 乙紧接着保存草稿，推进数据库中的草稿修订戳
        WfDefinitionEntity savedByB = service.saveGraph(userB, id, new SaveGraphRequest("{\"nodes\":[\"B\"]}", "[]", revA));
        OffsetDateTime revB = savedByB.getUpdatedAt();
        assertNotEquals(revA, revB);

        // 甲用自己的 revA 发起发布 -> 应被 409 拦截，绝不发布乙的草稿
        BusinessException conflictEx = assertThrows(
                BusinessException.class,
                () -> service.publish(userA, id, new PublishDefinitionRequest(revA))
        );
        assertEquals(409, conflictEx.getCode());
        assertEquals("workflow.definition.draft_conflict", conflictEx.getMessageCode());
        verify(versionMapper, never()).insert(any(WfDefinitionVersionEntity.class));

        // 模拟事务内 CAS 更新行数为 0（查询后被并发修改）-> 同样抛出 409
        when(definitionMapper.update(any())).thenReturn(0);
        BusinessException casEx = assertThrows(
                BusinessException.class,
                () -> service.publish(userB, id, new PublishDefinitionRequest(revB))
        );
        assertEquals(409, casEx.getCode());
        assertEquals("workflow.definition.draft_conflict", casEx.getMessageCode());
    }

    @Test
    @SuppressWarnings("unchecked")
    void publish_shouldRejectEmptyPaddedDuplicateAndCaseCollidingStaticOptions_WF38_WF39() {
        UserContext user = sampleUser();
        UUID id = UUID.randomUUID();
        WfDefinitionEntity existing = new WfDefinitionEntity();
        existing.setId(id);
        existing.setTenantId("tenant-1");
        existing.setCurrentVersion(0);
        existing.setDraftGraph("{}");
        when(definitionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(existing);
        WorkflowGraph simpleGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束", Map.of(), Map.of())
                ),
                List.of(new WorkflowGraph.WorkflowEdge("e1", "start_1", "end_1", null, ""))
        );
        when(workflowEngine.parseGraph(any())).thenReturn(simpleGraph);

        // WF-38: 重复选项值 opt2 / opt2
        existing.setDraftForm("""
                {"version":2,"items":[
                  {"id":"f1","widget":"RADIO","field":"choice","label":"单选","options":[
                    {"label":"甲","value":"opt2"},{"label":"乙","value":"opt2"}
                  ]}
                ]}
                """);
        BusinessException dupOptEx = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.form_option_value_duplicate", dupOptEx.getMessageCode());

        // WF-38: 空选项值
        existing.setDraftForm("""
                {"version":2,"items":[
                  {"id":"f1","widget":"SELECT","field":"choice","label":"下拉","options":[
                    {"label":"甲","value":"opt1"},{"label":"乙","value":""}
                  ]}
                ]}
                """);
        BusinessException emptyOptEx = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.form_option_value_required", emptyOptEx.getMessageCode());

        // WF-39: 仅大小写不同的选项值 A / a
        existing.setDraftForm("""
                {"version":2,"items":[
                  {"id":"f1","widget":"CHECKBOX","field":"choice","label":"多选","options":[
                    {"label":"大写A","value":"A"},{"label":"小写a","value":"a"}
                  ]}
                ]}
                """);
        BusinessException caseDupEx = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.form_option_value_duplicate", caseDupEx.getMessageCode());

        // WF-39: 含首尾空格的选项值 " A "
        existing.setDraftForm("""
                {"version":2,"items":[
                  {"id":"f1","widget":"RADIO","field":"choice","label":"单选","options":[
                    {"label":"甲","value":"A"},{"label":"乙","value":" A "}
                  ]}
                ]}
                """);
        BusinessException paddedOptEx = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.form_option_value_invalid", paddedOptEx.getMessageCode());
    }

    @Test
    @SuppressWarnings("unchecked")
    void publish_shouldRejectDuplicateNodeIdsBranchIdsAndMissingOrMultipleDefaultBranch_WF40_WF41() {
        UserContext user = sampleUser();
        UUID id = UUID.randomUUID();
        WfDefinitionEntity existing = new WfDefinitionEntity();
        existing.setId(id);
        existing.setTenantId("tenant-1");
        existing.setCurrentVersion(0);
        existing.setDraftGraph("{}");
        existing.setDraftForm("[]");
        when(definitionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(existing);

        // WF-40: 重复节点 ID (两个节点同为 x)
        WorkflowGraph dupNodeGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("x", "CC", "抄送", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("x", "APPROVAL", "审批", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start_1", "x", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "x", "end_1", null, "")
                )
        );
        when(workflowEngine.parseGraph(any())).thenReturn(dupNodeGraph);
        BusinessException dupNodeEx = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.graph_duplicate_node_id", dupNodeEx.getMessageCode());

        // WF-40: 条件节点内普通分支与默认分支共用分支 ID "yes"
        WorkflowGraph dupBranchGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("cond_1", "CONDITION", "条件", Map.of(), Map.of(
                                "branches", List.of(
                                        Map.of("id", "yes", "label", "命中", "expression", "start.x", "operator", "EQ", "value", "A"),
                                        Map.of("id", "yes", "label", "默认", "isDefault", true)
                                )
                        )),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束1", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_2", "END", "结束2", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start_1", "cond_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "cond_1", "end_1", "yes", ""),
                        new WorkflowGraph.WorkflowEdge("e3", "cond_1", "end_2", "yes", "")
                )
        );
        when(workflowEngine.parseGraph(any())).thenReturn(dupBranchGraph);
        BusinessException dupBranchEx = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.graph_condition_branch_duplicate_id", dupBranchEx.getMessageCode());

        // WF-41: 缺少默认分支
        WorkflowGraph noDefaultBranchGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("cond_1", "CONDITION", "条件", Map.of(), Map.of(
                                "branches", List.of(
                                        Map.of("id", "b1", "label", "命中", "expression", "start.x", "operator", "EQ", "value", "A")
                                )
                        )),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start_1", "cond_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "cond_1", "end_1", "b1", "")
                )
        );
        when(workflowEngine.parseGraph(any())).thenReturn(noDefaultBranchGraph);
        BusinessException noDefEx = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.graph_condition_default_branch_required", noDefEx.getMessageCode());

        // WF-41: 存在多个默认分支
        WorkflowGraph multiDefaultGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("cond_1", "CONDITION", "条件", Map.of(), Map.of(
                                "branches", List.of(
                                        Map.of("id", "b_def1", "label", "默认1", "isDefault", true),
                                        Map.of("id", "b_def2", "label", "默认2", "isDefault", true)
                                )
                        )),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束1", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_2", "END", "结束2", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start_1", "cond_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "cond_1", "end_1", "b_def1", ""),
                        new WorkflowGraph.WorkflowEdge("e3", "cond_1", "end_2", "b_def2", "")
                )
        );
        when(workflowEngine.parseGraph(any())).thenReturn(multiDefaultGraph);
        BusinessException multiDefEx = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.graph_condition_default_branch_duplicate", multiDefEx.getMessageCode());

        // WF-40 保留合法能力：单个合法分支连接多个不同结束节点，仍允许通过发布校验
        WorkflowGraph singleBranchMultiTargetGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("cond_1", "CONDITION", "条件", Map.of(), Map.of(
                                "branches", List.of(
                                        Map.of("id", "yes", "label", "命中", "expression", "start.x", "operator", "EQ", "value", "A"),
                                        Map.of("id", "b_def", "label", "默认", "isDefault", true)
                                )
                        )),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束1", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_2", "END", "结束2", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_3", "END", "结束3", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start_1", "cond_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "cond_1", "end_1", "yes", ""),
                        new WorkflowGraph.WorkflowEdge("e3", "cond_1", "end_2", "yes", ""),
                        new WorkflowGraph.WorkflowEdge("e4", "cond_1", "end_3", "b_def", "")
                )
        );
        when(workflowEngine.parseGraph(any())).thenReturn(singleBranchMultiTargetGraph);
        WfDefinitionEntity published = service.publish(user, id);
        assertEquals(1, published.getCurrentVersion());
    }

    @Test
    @SuppressWarnings("unchecked")
    void publish_shouldRejectEmptyBranchListBlankBranchIdAndUnknownOperator_WF41Ext_WF44() {
        UserContext user = sampleUser();
        UUID id = UUID.randomUUID();
        WfDefinitionEntity existing = new WfDefinitionEntity();
        existing.setId(id);
        existing.setTenantId("tenant-1");
        existing.setCurrentVersion(0);
        existing.setDraftGraph("{}");
        existing.setDraftForm("[]");
        when(definitionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(existing);

        // WF-41 延伸：branches 为空列表 [] -> 拒绝发布
        WorkflowGraph emptyBranchesGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("cond_1", "CONDITION", "空分支条件", Map.of(), Map.of("branches", List.of())),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束1", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_2", "END", "结束2", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start_1", "cond_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "cond_1", "end_1", "yes", ""),
                        new WorkflowGraph.WorkflowEdge("e3", "cond_1", "end_2", "no", "")
                )
        );
        when(workflowEngine.parseGraph(any())).thenReturn(emptyBranchesGraph);
        BusinessException emptyBranchesEx = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.graph_condition_branches_required", emptyBranchesEx.getMessageCode());

        // WF-41 延伸：普通分支 ID 为空，另有合法默认分支 -> 拒绝发布
        WorkflowGraph blankBranchIdGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("cond_1", "CONDITION", "空ID条件", Map.of(), Map.of(
                                "branches", List.of(
                                        Map.of("id", "", "label", "无ID", "expression", "start.x", "operator", "EQ", "value", "A"),
                                        Map.of("id", "no", "label", "默认", "isDefault", true)
                                )
                        )),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束1", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_2", "END", "结束2", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start_1", "cond_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "cond_1", "end_1", "yes", ""),
                        new WorkflowGraph.WorkflowEdge("e3", "cond_1", "end_2", "no", "")
                )
        );
        when(workflowEngine.parseGraph(any())).thenReturn(blankBranchIdGraph);
        BusinessException blankIdEx = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.graph_condition_branch_id_required", blankIdEx.getMessageCode());

        // WF-44：未知运算符 GTEQ -> 拒绝发布
        WorkflowGraph unknownOpGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("cond_1", "CONDITION", "运算符条件", Map.of(), Map.of(
                                "branches", List.of(
                                        Map.of("id", "yes", "label", "大额", "expression", "start.amount", "operator", "GTEQ", "value", "10000"),
                                        Map.of("id", "no", "label", "默认", "isDefault", true)
                                )
                        )),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束1", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_2", "END", "结束2", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start_1", "cond_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "cond_1", "end_1", "yes", ""),
                        new WorkflowGraph.WorkflowEdge("e3", "cond_1", "end_2", "no", "")
                )
        );
        when(workflowEngine.parseGraph(any())).thenReturn(unknownOpGraph);
        BusinessException unknownOpEx = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.graph_condition_branch_operator_unsupported", unknownOpEx.getMessageCode());

        // WF-44：历史别名 >=、== 及未填写运算符（默认 EQ） -> 允许发布
        WorkflowGraph aliasOpGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("cond_1", "CONDITION", "别名条件", Map.of(), Map.of(
                                "branches", List.of(
                                        Map.of("id", "b1", "label", "大于等于别名", "expression", "start.amount", "operator", ">=", "value", "10000"),
                                        Map.of("id", "b2", "label", "未填运算符", "expression", "start.code", "operator", "", "value", "OK"),
                                        Map.of("id", "no", "label", "默认", "isDefault", true)
                                )
                        )),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束1", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_2", "END", "结束2", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_3", "END", "结束3", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start_1", "cond_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "cond_1", "end_1", "b1", ""),
                        new WorkflowGraph.WorkflowEdge("e3", "cond_1", "end_2", "b2", ""),
                        new WorkflowGraph.WorkflowEdge("e4", "cond_1", "end_3", "no", "")
                )
        );
        when(workflowEngine.parseGraph(any())).thenReturn(aliasOpGraph);
        WfDefinitionEntity published = service.publish(user, id);
        assertEquals(1, published.getCurrentVersion());
    }

    @Test
    @SuppressWarnings("unchecked")
    void publish_shouldValidateConditionFormFieldReferencesWhilePreservingCompatPaths_WF42() {
        UserContext user = sampleUser();
        UUID id = UUID.randomUUID();
        WfDefinitionEntity existing = new WfDefinitionEntity();
        existing.setId(id);
        existing.setTenantId("tenant-1");
        existing.setCurrentVersion(0);
        existing.setDraftGraph("{}");
        when(definitionMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(existing);

        WorkflowGraph oldExprGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("cond_1", "CONDITION", "金额判断", Map.of(), Map.of(
                                "branches", List.of(
                                        Map.of("id", "high", "label", "大额", "expression", "start.amount", "operator", "GTE", "value", "10000"),
                                        Map.of("id", "def", "label", "默认", "isDefault", true)
                                )
                        )),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "大额结束", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_2", "END", "普通结束", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start_1", "cond_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "cond_1", "end_1", "high", ""),
                        new WorkflowGraph.WorkflowEdge("e3", "cond_1", "end_2", "def", "")
                )
        );
        when(workflowEngine.parseGraph(any())).thenReturn(oldExprGraph);

        // 1. 字段改名：amount -> total，原条件仍写 start.amount -> 拒绝发布
        existing.setDraftForm("""
                {"version":2,"items":[{"id":"f1","widget":"NUMBER","field":"total","label":"总金额"}]}
                """);
        BusinessException renamedEx = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.graph_condition_branch_form_field_missing", renamedEx.getMessageCode());

        // 2. 删除表单全部字段（V2 空表单）：原条件仍写 start.amount -> 拒绝发布
        existing.setDraftForm("{\"version\":2,\"items\":[]}");
        BusinessException deletedEx = assertThrows(BusinessException.class, () -> service.publish(user, id));
        assertEquals("workflow.definition.graph_condition_branch_form_field_missing", deletedEx.getMessageCode());

        // 3. 无表单纯编排流程（"[]"）：放行 start.amount
        existing.setDraftForm("[]");
        assertEquals(1, service.publish(user, id).getCurrentVersion());

        // 4. 修正表达式为 start.total，同时混用系统字段、动态节点输出、模板包裹与 form.* 兼容路径 -> 发布通过
        existing.setDraftForm("""
                {"version":2,"items":[{"id":"f1","widget":"NUMBER","field":"total","label":"总金额"}]}
                """);
        WorkflowGraph compatGraph = new WorkflowGraph(
                List.of(
                        new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("cond_1", "CONDITION", "多路径判断", Map.of(), Map.of(
                                "branches", List.of(
                                        Map.of("id", "b1", "label", "修正后字段", "expression", "start.total", "operator", "GTE", "value", "10000"),
                                        Map.of("id", "b2", "label", "模板包裹", "expression", "{{form.total}}", "operator", "GT", "value", "5000"),
                                        Map.of("id", "b3", "label", "系统字段", "expression", "start.title", "operator", "CONTAINS", "value", "紧急"),
                                        Map.of("id", "b4", "label", "动态AI路径", "expression", "ai_1.riskLevel", "operator", "EQ", "value", "HIGH"),
                                        Map.of("id", "def", "label", "默认", "isDefault", true)
                                )
                        )),
                        new WorkflowGraph.WorkflowNode("end_1", "END", "结束1", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_2", "END", "结束2", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_3", "END", "结束3", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_4", "END", "结束4", Map.of(), Map.of()),
                        new WorkflowGraph.WorkflowNode("end_5", "END", "结束5", Map.of(), Map.of())
                ),
                List.of(
                        new WorkflowGraph.WorkflowEdge("e1", "start_1", "cond_1", null, ""),
                        new WorkflowGraph.WorkflowEdge("e2", "cond_1", "end_1", "b1", ""),
                        new WorkflowGraph.WorkflowEdge("e3", "cond_1", "end_2", "b2", ""),
                        new WorkflowGraph.WorkflowEdge("e4", "cond_1", "end_3", "b3", ""),
                        new WorkflowGraph.WorkflowEdge("e5", "cond_1", "end_4", "b4", ""),
                        new WorkflowGraph.WorkflowEdge("e6", "cond_1", "end_5", "def", "")
                )
        );
        when(workflowEngine.parseGraph(any())).thenReturn(compatGraph);
        WfDefinitionEntity republished = service.publish(user, id);
        assertEquals(2, republished.getCurrentVersion());
    }

    private UserContext sampleUser() {
        UUID orgId = UUID.randomUUID();
        return new UserContext(
                UUID.randomUUID().toString(), "alice", "tenant-1",
                Set.of("ADMIN"), Set.of("wf:def:manage"), true,
                orgId.toString(), "ORG_ROOT", DataScopeType.ALL, Set.of(orgId.toString())
        );
    }
}
