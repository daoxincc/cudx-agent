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
import com.cudx.cloud.workflow.dto.SaveDefinitionRequest;
import com.cudx.cloud.workflow.dto.SaveGraphRequest;
import com.cudx.cloud.workflow.dto.WorkflowPageQuery;
import com.cudx.cloud.workflow.engine.WorkflowEngine;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfDefinitionEntity;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import com.cudx.cloud.workflow.mapper.WfDefinitionMapper;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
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
        assertEquals(user.userId(), created.getCreatedBy());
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

        // 保存画布（校验必须有 START 节点）
        WorkflowGraph validGraph = new WorkflowGraph(
                List.of(new WorkflowGraph.WorkflowNode("start_1", "START", "开始", Map.of(), Map.of())),
                List.of()
        );
        when(workflowEngine.parseGraph(any())).thenReturn(validGraph);
        service.saveGraph(user, id, new SaveGraphRequest("{\"nodes\":[{\"id\":\"start_1\",\"type\":\"START\"}]}", "[]"));

        // 未发布前不能切换为 PUBLISHED
        assertThrows(BusinessException.class, () -> service.toggleStatus(user, id, "PUBLISHED"));
        assertThrows(BusinessException.class, () -> service.toggleStatus(user, id, "UNKNOWN"));

        // 发布新版本
        WfDefinitionEntity published = service.publish(user, id);
        assertEquals(1, published.getCurrentVersion());
        assertEquals("PUBLISHED", published.getStatus());
        verify(versionMapper).insert(any(WfDefinitionVersionEntity.class));

        // 禁用与逻辑删除
        WfDefinitionEntity disabled = service.toggleStatus(user, id, "DISABLED");
        assertEquals("DISABLED", disabled.getStatus());

        service.delete(user, id);
        verify(definitionMapper).update(any(LambdaUpdateWrapper.class));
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
