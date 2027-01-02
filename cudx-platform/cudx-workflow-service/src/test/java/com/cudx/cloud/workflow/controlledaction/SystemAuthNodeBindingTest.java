package com.cudx.cloud.workflow.controlledaction;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.cudx.cloud.api.system.client.SystemAuthClient;
import com.cudx.cloud.api.workflow.ai.WorkflowReleaseBundleClient;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.type.ObjectTypeHandler;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link SystemAuthPreExecutionVerifier} 审批节点精确绑定与防同图借权安全单元测试。
 */
@ExtendWith(MockitoExtension.class)
class SystemAuthNodeBindingTest {

    private static final String TENANT_ID = "tenant-pilot";
    private static final String ACTION_CODE = "erp.order.modify";
    private static final String ENDPOINT_CODE = "erp.order.modify";
    private static final String STARTER_ID = "starter-user-1";
    private static final int FLOW_VERSION = 3;

    @Mock
    private SystemAuthClient systemAuthClient;
    @Mock
    private WfInstanceMapper instanceMapper;
    @Mock
    private WfDefinitionVersionMapper versionMapper;
    @Mock
    private WfNodeExecutionMapper nodeExecutionMapper;
    @Mock
    private WorkflowReleaseBundleClient releaseBundleClient;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private SystemAuthPreExecutionVerifier verifier;

    private UUID definitionId;
    private UUID instanceId;
    private UUID orgId;
    private UUID nodeExecutionId;

    @BeforeAll
    static void initTableInfo() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.getTypeHandlerRegistry().register(UUID.class, ObjectTypeHandler.class);
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(configuration, "");
        TableInfoHelper.initTableInfo(assistant, WfDefinitionVersionEntity.class);
    }

    @BeforeEach
    void setUp() {
        verifier = new SystemAuthPreExecutionVerifier(
                systemAuthClient,
                instanceMapper,
                versionMapper,
                nodeExecutionMapper,
                releaseBundleClient,
                objectMapper
        );
        definitionId = UUID.randomUUID();
        instanceId = UUID.randomUUID();
        orgId = UUID.randomUUID();
        nodeExecutionId = UUID.randomUUID();
    }

    @Test
    @DisplayName("同图借权拒绝：绑定未声明/异动作/异端点/不存在节点的动作禁止借用同图其他审批节点声明")
    void boundAction_cannotBorrowAuthorizationFromOtherApprovalNodesInSameGraph() {
        String graphJson = """
                {
                  "nodes": [
                    {"id":"start-1","type":"START","label":"开始","position":{"x":0,"y":0},"config":{}},
                    {"id":"agent-a","type":"AI_AGENT","label":"订单助手","position":{"x":120,"y":0},"config":{"agentAppCode":"agent-a"}},
                    {"id":"appr-plain","type":"APPROVAL","label":"普通审批","position":{"x":240,"y":0},"config":{}},
                    {"id":"appr-other-action","type":"APPROVAL","label":"取消审批","position":{"x":240,"y":120},"config":{"controlledActionCode":"erp.order.cancel","controlledEndpointCode":"erp.order.modify"}},
                    {"id":"appr-other-endpoint","type":"APPROVAL","label":"异端点审批","position":{"x":240,"y":240},"config":{"controlledActionCode":"erp.order.modify","controlledEndpointCode":"erp.order.other"}},
                    {"id":"appr-authorized","type":"APPROVAL","label":"受控改单审批","position":{"x":240,"y":360},"config":{"controlledActionCode":"erp.order.modify","controlledEndpointCode":"erp.order.modify","sourceAgentNodeId":"agent-a"}},
                    {"id":"end-1","type":"END","label":"结束","position":{"x":420,"y":0},"config":{}}
                  ],
                  "edges": [
                    {"id":"e1","source":"start-1","target":"agent-a","sourceHandle":null,"label":""},
                    {"id":"e2","source":"agent-a","target":"appr-plain","sourceHandle":null,"label":""},
                    {"id":"e3","source":"appr-plain","target":"end-1","sourceHandle":null,"label":""}
                  ]
                }
                """;
        WfInstanceEntity instance = buildInstance("{}");
        WfDefinitionVersionEntity version = buildVersion(graphJson);
        when(instanceMapper.selectById(instanceId)).thenReturn(instance);
        when(versionMapper.selectOne(versionQuery(definitionId, FLOW_VERSION))).thenReturn(version);

        for (String unauthorizedNodeId : new String[]{
                "appr-plain", "appr-other-action", "appr-other-endpoint", "appr-ghost"}) {
            UUID execId = UUID.randomUUID();
            WfControlledActionEntity action = buildBoundAction(execId);
            WfNodeExecutionEntity nodeExec = buildNodeExecution(execId, unauthorizedNodeId, WorkflowNodeType.APPROVAL.name());
            when(nodeExecutionMapper.selectById(execId)).thenReturn(nodeExec);

            assertFalse(verifier.isAgentAuthorizedForAction(action));
            verify(nodeExecutionMapper).selectById(execId);
        }
        verifyNoInteractions(releaseBundleClient);
    }

    @Test
    @DisplayName("缺失执行记录与缺失依赖：未装配 nodeExecutionMapper、缺 nodeExecutionId 或查无执行记录一律拒绝且不调控制面")
    void boundAction_missingNodeExecutionOrMapperRejectedWithoutControlPlaneCall() {
        WfControlledActionEntity action = buildBoundAction(nodeExecutionId);

        // 1. 未装配 nodeExecutionMapper（旧 5 参构造）-> 实体入口直接 fail-closed 拒绝
        SystemAuthPreExecutionVerifier verifierWithoutNodeMapper = new SystemAuthPreExecutionVerifier(
                systemAuthClient, instanceMapper, versionMapper, releaseBundleClient, objectMapper);
        assertFalse(verifierWithoutNodeMapper.isAgentAuthorizedForAction(action));
        verifyNoInteractions(instanceMapper, versionMapper, releaseBundleClient);

        // 2. 动作缺少 nodeExecutionId -> 拒绝
        WfControlledActionEntity missingExecIdAction = buildBoundAction(null);
        assertFalse(verifier.isAgentAuthorizedForAction(missingExecIdAction));
        verifyNoInteractions(instanceMapper, nodeExecutionMapper, versionMapper, releaseBundleClient);

        // 3. nodeExecutionMapper 按 nodeExecutionId 查无记录 -> 拒绝
        when(instanceMapper.selectById(instanceId)).thenReturn(buildInstance("{}"));
        when(nodeExecutionMapper.selectById(nodeExecutionId)).thenReturn(null);
        assertFalse(verifier.isAgentAuthorizedForAction(action));
        verify(nodeExecutionMapper).selectById(nodeExecutionId);
        verifyNoInteractions(versionMapper, releaseBundleClient);
    }

    @Test
    @DisplayName("执行记录篡改/跨实例/跨租户/空 nodeId 均在加载流程图与调用控制面前拒绝")
    void boundAction_invalidNodeExecutionBindingRejectedWithoutControlPlaneCall() {
        when(instanceMapper.selectById(instanceId)).thenReturn(buildInstance("{}"));

        // 1. 执行记录 id 与动作 nodeExecutionId 不一致
        UUID execWrongId = UUID.randomUUID();
        WfNodeExecutionEntity wrongIdExec = buildNodeExecution(UUID.randomUUID(), "appr-a", WorkflowNodeType.APPROVAL.name());
        when(nodeExecutionMapper.selectById(execWrongId)).thenReturn(wrongIdExec);
        assertFalse(verifier.isAgentAuthorizedForAction(buildBoundAction(execWrongId)));

        // 2. 跨实例执行记录
        UUID execCrossInstance = UUID.randomUUID();
        WfNodeExecutionEntity crossInstanceExec = buildNodeExecution(execCrossInstance, "appr-a", WorkflowNodeType.APPROVAL.name());
        crossInstanceExec.setInstanceId(UUID.randomUUID());
        when(nodeExecutionMapper.selectById(execCrossInstance)).thenReturn(crossInstanceExec);
        assertFalse(verifier.isAgentAuthorizedForAction(buildBoundAction(execCrossInstance)));

        // 3. 跨租户执行记录
        UUID execCrossTenant = UUID.randomUUID();
        WfNodeExecutionEntity crossTenantExec = buildNodeExecution(execCrossTenant, "appr-a", WorkflowNodeType.APPROVAL.name());
        crossTenantExec.setTenantId("tenant-other");
        when(nodeExecutionMapper.selectById(execCrossTenant)).thenReturn(crossTenantExec);
        assertFalse(verifier.isAgentAuthorizedForAction(buildBoundAction(execCrossTenant)));

        // 4. 空白 nodeId
        UUID execBlankNodeId = UUID.randomUUID();
        WfNodeExecutionEntity blankNodeIdExec = buildNodeExecution(execBlankNodeId, "   ", WorkflowNodeType.APPROVAL.name());
        when(nodeExecutionMapper.selectById(execBlankNodeId)).thenReturn(blankNodeIdExec);
        assertFalse(verifier.isAgentAuthorizedForAction(buildBoundAction(execBlankNodeId)));

        verifyNoInteractions(versionMapper, releaseBundleClient);
    }

    @Test
    @DisplayName("实例与动作租户、组织、发起人或实例 ID 不一致时一律拒绝且不调执行记录与控制面")
    void boundAction_instanceTenantOrgStarterMismatchRejectedWithoutControlPlaneCall() {
        WfControlledActionEntity action = buildBoundAction(nodeExecutionId);

        // 1. 实例租户与动作不一致
        WfInstanceEntity wrongTenantInst = buildInstance("{}");
        wrongTenantInst.setTenantId("tenant-other");
        when(instanceMapper.selectById(instanceId)).thenReturn(wrongTenantInst);
        assertFalse(verifier.isAgentAuthorizedForAction(action));

        // 2. 实例组织与动作不一致
        WfInstanceEntity wrongOrgInst = buildInstance("{}");
        wrongOrgInst.setOrgId(UUID.randomUUID());
        when(instanceMapper.selectById(instanceId)).thenReturn(wrongOrgInst);
        assertFalse(verifier.isAgentAuthorizedForAction(action));

        // 3. 实例发起人与动作不一致
        WfInstanceEntity wrongStarterInst = buildInstance("{}");
        wrongStarterInst.setStarterId("starter-other");
        when(instanceMapper.selectById(instanceId)).thenReturn(wrongStarterInst);
        assertFalse(verifier.isAgentAuthorizedForAction(action));

        // 4. 实例 ID 与动作不一致
        WfInstanceEntity wrongIdInst = buildInstance("{}");
        wrongIdInst.setId(UUID.randomUUID());
        when(instanceMapper.selectById(instanceId)).thenReturn(wrongIdInst);
        assertFalse(verifier.isAgentAuthorizedForAction(action));

        // 5. 动作缺少组织或发起人
        WfControlledActionEntity missingOrgAction = buildBoundAction(nodeExecutionId);
        missingOrgAction.setOrgId(null);
        assertFalse(verifier.isAgentAuthorizedForAction(missingOrgAction));

        WfControlledActionEntity missingStarterAction = buildBoundAction(nodeExecutionId);
        missingStarterAction.setStarterId(" ");
        assertFalse(verifier.isAgentAuthorizedForAction(missingStarterAction));

        verifyNoInteractions(nodeExecutionMapper, versionMapper, releaseBundleClient);
    }

    @Test
    @DisplayName("伪装节点拒绝：非 APPROVAL 执行记录或非 APPROVAL 流程节点伪造受控声明在双入口均拒绝且不调控制面")
    void spoofedNonApprovalNode_rejectedForBothBoundAndLegacyEntriesWithoutControlPlaneCall() {
        String spoofGraphJson = """
                {
                  "nodes": [
                    {"id":"start-1","type":"START","label":"开始","position":{"x":0,"y":0},"config":{}},
                    {"id":"agent-spoof","type":"AI_AGENT","label":"伪装AI节点","position":{"x":120,"y":0},"config":{"agentAppCode":"agent-a","controlledActionCode":"erp.order.modify","controlledEndpointCode":"erp.order.modify"}},
                    {"id":"http-spoof","type":"HTTP","label":"伪装HTTP节点","position":{"x":240,"y":0},"config":{"controlledActionCode":"erp.order.modify","controlledEndpointCode":"erp.order.modify"}},
                    {"id":"end-1","type":"END","label":"结束","position":{"x":360,"y":0},"config":{}}
                  ],
                  "edges": [
                    {"id":"e1","source":"start-1","target":"agent-spoof","sourceHandle":null,"label":""},
                    {"id":"e2","source":"agent-spoof","target":"http-spoof","sourceHandle":null,"label":""},
                    {"id":"e3","source":"http-spoof","target":"end-1","sourceHandle":null,"label":""}
                  ]
                }
                """;
        when(instanceMapper.selectById(instanceId)).thenReturn(buildInstance("{}"));
        when(versionMapper.selectOne(versionQuery(definitionId, FLOW_VERSION))).thenReturn(buildVersion(spoofGraphJson));

        // 1. 执行记录自身节点类型非 APPROVAL（例如 AI_AGENT）-> 直接拒绝
        UUID execNonApprovalType = UUID.randomUUID();
        when(nodeExecutionMapper.selectById(execNonApprovalType))
                .thenReturn(buildNodeExecution(execNonApprovalType, "agent-spoof", WorkflowNodeType.AI_AGENT.name()));
        assertFalse(verifier.isAgentAuthorizedForAction(buildBoundAction(execNonApprovalType)));

        // 2. 执行记录伪称 APPROVAL，但图中绑定节点 agent-spoof / http-spoof 实际类型不是 APPROVAL -> 拒绝
        UUID execSpoofAgentNode = UUID.randomUUID();
        when(nodeExecutionMapper.selectById(execSpoofAgentNode))
                .thenReturn(buildNodeExecution(execSpoofAgentNode, "agent-spoof", WorkflowNodeType.APPROVAL.name()));
        assertFalse(verifier.isAgentAuthorizedForAction(buildBoundAction(execSpoofAgentNode)));

        UUID execSpoofHttpNode = UUID.randomUUID();
        when(nodeExecutionMapper.selectById(execSpoofHttpNode))
                .thenReturn(buildNodeExecution(execSpoofHttpNode, "http-spoof", WorkflowNodeType.APPROVAL.name()));
        assertFalse(verifier.isAgentAuthorizedForAction(buildBoundAction(execSpoofHttpNode)));

        // 3. 旧四参数入口面对仅含伪装非 APPROVAL 节点的图 -> 拒绝
        assertFalse(verifier.isAgentAuthorizedForAction(TENANT_ID, instanceId, ACTION_CODE, ENDPOINT_CODE));
        verifyNoInteractions(releaseBundleClient);
    }

    @Test
    @DisplayName("重复声明拒绝：实体入口拒绝重复 nodeId，旧四参数入口拒绝多个 APPROVAL 节点歧义声明且不调控制面")
    void duplicateDeclaration_rejectedForBothBoundAndLegacyEntriesWithoutControlPlaneCall() {
        // 1. 实体入口：图中出现两个相同 id=appr-dup 的节点 -> 拒绝
        String duplicateIdGraphJson = """
                {
                  "nodes": [
                    {"id":"start-1","type":"START","label":"开始","position":{"x":0,"y":0},"config":{}},
                    {"id":"agent-a","type":"AI_AGENT","label":"智能体A","position":{"x":120,"y":0},"config":{"agentAppCode":"agent-a"}},
                    {"id":"appr-dup","type":"APPROVAL","label":"重复审批1","position":{"x":240,"y":0},"config":{"controlledActionCode":"erp.order.modify","controlledEndpointCode":"erp.order.modify","sourceAgentNodeId":"agent-a"}},
                    {"id":"appr-dup","type":"APPROVAL","label":"重复审批2","position":{"x":240,"y":120},"config":{"controlledActionCode":"erp.order.modify","controlledEndpointCode":"erp.order.modify","sourceAgentNodeId":"agent-a"}},
                    {"id":"end-1","type":"END","label":"结束","position":{"x":360,"y":0},"config":{}}
                  ],
                  "edges": [
                    {"id":"e1","source":"start-1","target":"agent-a","sourceHandle":null,"label":""},
                    {"id":"e2","source":"agent-a","target":"appr-dup","sourceHandle":null,"label":""},
                    {"id":"e3","source":"appr-dup","target":"end-1","sourceHandle":null,"label":""}
                  ]
                }
                """;
        when(instanceMapper.selectById(instanceId)).thenReturn(buildInstance("{}"));
        when(versionMapper.selectOne(versionQuery(definitionId, FLOW_VERSION)))
                .thenReturn(buildVersion(duplicateIdGraphJson));
        when(nodeExecutionMapper.selectById(nodeExecutionId))
                .thenReturn(buildNodeExecution(nodeExecutionId, "appr-dup", WorkflowNodeType.APPROVAL.name()));

        assertFalse(verifier.isAgentAuthorizedForAction(buildBoundAction(nodeExecutionId)));
        // 旧四参数入口面对重复声明同样按歧义拒绝
        assertFalse(verifier.isAgentAuthorizedForAction(TENANT_ID, instanceId, ACTION_CODE, ENDPOINT_CODE));
        verifyNoInteractions(releaseBundleClient);
    }

    /** 已引用的智能体必须具有唯一节点和可核验的应用身份。 */
    @Test
    void missingAgentIdentityOrDuplicateSourceId_mustNotSkipAuthorization() {
        String graph = """
                {"nodes":[
                  {"id":"source","type":"AI_AGENT","config":{}},
                  {"id":"approval","type":"APPROVAL","config":{"sourceAgentNodeId":"source",
                   "controlledActionCode":"erp.order.modify","controlledEndpointCode":"erp.order.modify"}}
                ],"edges":[]}
                """;
        WfDefinitionVersionEntity version = buildVersion(graph);
        when(instanceMapper.selectById(instanceId)).thenReturn(buildInstance("{}"));
        when(nodeExecutionMapper.selectById(nodeExecutionId))
                .thenReturn(buildNodeExecution(nodeExecutionId, "approval", WorkflowNodeType.APPROVAL.name()));
        when(versionMapper.selectOne(versionQuery(definitionId, FLOW_VERSION))).thenReturn(version);
        WfControlledActionEntity action = buildBoundAction(nodeExecutionId);
        assertFalse(verifier.isAgentAuthorizedForAction(action));
        version.setGraphJson(graph.replace("\"config\":{}", """
                "config":{"agentAppCode":"agent-a"}},
                {"id":"source","type":"AI_AGENT","config":{"agentAppCode":"agent-b"}"""));
        assertEquals(3, objectMapper.readTree(version.getGraphJson()).get("nodes").size());
        assertFalse(verifier.isAgentAuthorizedForAction(action));
        verify(versionMapper, times(2)).selectOne(versionQuery(definitionId, FLOW_VERSION));
        verifyNoInteractions(releaseBundleClient);
    }

    @Test
    @DisplayName("同动作不同来源节点精确匹配：实体入口按绑定节点精确归属对应来源 Agent，旧四参数入口拒绝歧义且不改变来源优先级")
    void sameActionDifferentSourceNodes_exactBoundNodeMatchAndPriorityPreserved() {
        String dualBranchGraphJson = """
                {
                  "nodes": [
                    {"id":"start-1","type":"START","label":"开始","position":{"x":0,"y":0},"config":{}},
                    {"id":"fork-1","type":"PARALLEL","label":"并行分叉","position":{"x":100,"y":0},"config":{}},
                    {"id":"agent-a","type":"AI_AGENT","label":"低权智能体A","position":{"x":220,"y":-80},"config":{"agentAppCode":"agent-a"}},
                    {"id":"appr-a","type":"APPROVAL","label":"A分支改单审批","position":{"x":340,"y":-80},"config":{"controlledActionCode":"erp.order.modify","controlledEndpointCode":"erp.order.modify","sourceAgentNodeId":"agent-a"}},
                    {"id":"agent-b","type":"AI_AGENT","label":"高权智能体B","position":{"x":220,"y":80},"config":{"agentAppCode":"agent-b"}},
                    {"id":"appr-b","type":"APPROVAL","label":"B分支改单审批","position":{"x":340,"y":80},"config":{"controlledActionCode":"erp.order.modify","controlledEndpointCode":"erp.order.modify","sourceAgentNodeId":"agent-b"}},
                    {"id":"join-1","type":"PARALLEL","label":"并行汇聚","position":{"x":460,"y":0},"config":{}},
                    {"id":"end-1","type":"END","label":"结束","position":{"x":560,"y":0},"config":{}}
                  ],
                  "edges": [
                    {"id":"e1","source":"start-1","target":"fork-1","sourceHandle":null,"label":""},
                    {"id":"e2","source":"fork-1","target":"agent-a","sourceHandle":null,"label":""},
                    {"id":"e3","source":"agent-a","target":"appr-a","sourceHandle":null,"label":""},
                    {"id":"e4","source":"appr-a","target":"join-1","sourceHandle":null,"label":""},
                    {"id":"e5","source":"fork-1","target":"agent-b","sourceHandle":null,"label":""},
                    {"id":"e6","source":"agent-b","target":"appr-b","sourceHandle":null,"label":""},
                    {"id":"e7","source":"appr-b","target":"join-1","sourceHandle":null,"label":""},
                    {"id":"e8","source":"join-1","target":"end-1","sourceHandle":null,"label":""}
                  ]
                }
                """;
        WfInstanceEntity instance = buildInstance("{}");
        when(instanceMapper.selectById(instanceId)).thenReturn(instance);
        when(versionMapper.selectOne(versionQuery(definitionId, FLOW_VERSION)))
                .thenReturn(buildVersion(dualBranchGraphJson));

        // 1. 旧四参数入口无节点绑定，遇到同动作两个 APPROVAL 节点必须拒绝歧义，且零控制面调用
        assertFalse(verifier.isAgentAuthorizedForAction(TENANT_ID, instanceId, ACTION_CODE, ENDPOINT_CODE));
        verifyNoInteractions(releaseBundleClient);

        // 2. 实体入口绑定 appr-a：仅按 appr-a 的 sourceAgentNodeId=agent-a 向控制面校验，严禁错用 agent-b
        UUID execA = UUID.randomUUID();
        when(nodeExecutionMapper.selectById(execA))
                .thenReturn(buildNodeExecution(execA, "appr-a", WorkflowNodeType.APPROVAL.name()));
        when(releaseBundleClient.isAgentActionAuthorized(TENANT_ID, null, "agent-a", ACTION_CODE, ENDPOINT_CODE))
                .thenReturn(R.ok(false));
        assertFalse(verifier.isAgentAuthorizedForAction(buildBoundAction(execA)));
        verify(releaseBundleClient).isAgentActionAuthorized(TENANT_ID, null, "agent-a", ACTION_CODE, ENDPOINT_CODE);
        verify(releaseBundleClient, never())
                .isAgentActionAuthorized(TENANT_ID, null, "agent-b", ACTION_CODE, ENDPOINT_CODE);

        when(releaseBundleClient.isAgentActionAuthorized(TENANT_ID, null, "agent-a", ACTION_CODE, ENDPOINT_CODE))
                .thenReturn(R.ok(true));
        assertTrue(verifier.isAgentAuthorizedForAction(buildBoundAction(execA)));
        verify(releaseBundleClient, times(2))
                .isAgentActionAuthorized(TENANT_ID, null, "agent-a", ACTION_CODE, ENDPOINT_CODE);

        // 3. 实体入口绑定 appr-b：精确按 appr-b 的 sourceAgentNodeId=agent-b 向控制面校验
        UUID execB = UUID.randomUUID();
        when(nodeExecutionMapper.selectById(execB))
                .thenReturn(buildNodeExecution(execB, "appr-b", WorkflowNodeType.APPROVAL.name()));
        when(releaseBundleClient.isAgentActionAuthorized(TENANT_ID, null, "agent-b", ACTION_CODE, ENDPOINT_CODE))
                .thenReturn(R.ok(true));
        assertTrue(verifier.isAgentAuthorizedForAction(buildBoundAction(execB)));
        verify(releaseBundleClient).isAgentActionAuthorized(TENANT_ID, null, "agent-b", ACTION_CODE, ENDPOINT_CODE);

        // 4. 维持现有来源 Agent 优先顺序：动作固化来源 > 实例冻结来源 > 审批节点 sourceAgentNodeId
        UUID frozenAgentId = UUID.randomUUID();
        instance.setFrozenDependencies("{\"agentAppId\":\"" + frozenAgentId + "\"}");
        when(releaseBundleClient.isAgentActionAuthorized(TENANT_ID, frozenAgentId, null, ACTION_CODE, ENDPOINT_CODE))
                .thenReturn(R.ok(true));
        assertTrue(verifier.isAgentAuthorizedForAction(buildBoundAction(execA)));
        verify(releaseBundleClient).isAgentActionAuthorized(TENANT_ID, frozenAgentId, null, ACTION_CODE, ENDPOINT_CODE);

        UUID pinnedAgentId = UUID.randomUUID();
        WfControlledActionEntity pinnedAction = buildBoundAction(execA);
        pinnedAction.setSourceAgentAppId(pinnedAgentId);
        pinnedAction.setSourceAgentAppCode("agent-pinned");
        when(releaseBundleClient.isAgentActionAuthorized(
                TENANT_ID, pinnedAgentId, "agent-pinned", ACTION_CODE, ENDPOINT_CODE))
                .thenReturn(R.ok(true));
        assertTrue(verifier.isAgentAuthorizedForAction(pinnedAction));
        verify(releaseBundleClient).isAgentActionAuthorized(
                TENANT_ID, pinnedAgentId, "agent-pinned", ACTION_CODE, ENDPOINT_CODE);
        verifyNoMoreInteractions(releaseBundleClient);
    }

    /**
     * 构造测试流程实例实体。
     *
     * @param frozenDependencies 实例冻结依赖 JSON
     * @return 流程实例实体
     */
    private WfInstanceEntity buildInstance(String frozenDependencies) {
        WfInstanceEntity instance = new WfInstanceEntity();
        instance.setId(instanceId);
        instance.setTenantId(TENANT_ID);
        instance.setOrgId(orgId);
        instance.setStarterId(STARTER_ID);
        instance.setDefinitionId(definitionId);
        instance.setVersion(FLOW_VERSION);
        instance.setFrozenDependencies(frozenDependencies);
        return instance;
    }

    /**
     * 构造测试流程版本快照实体。
     *
     * @param graphJson 流程图 JSON
     * @return 流程版本快照实体
     */
    private WfDefinitionVersionEntity buildVersion(String graphJson) {
        WfDefinitionVersionEntity version = new WfDefinitionVersionEntity();
        version.setTenantId(TENANT_ID);
        version.setDefinitionId(definitionId);
        version.setVersion(FLOW_VERSION);
        version.setGraphJson(graphJson);
        return version;
    }

    /**
     * 构造绑定指定节点执行记录的受控动作实体。
     *
     * @param execId 关联节点执行记录 ID
     * @return 受控动作实体
     */
    private WfControlledActionEntity buildBoundAction(UUID execId) {
        WfControlledActionEntity action = new WfControlledActionEntity();
        action.setId(UUID.randomUUID());
        action.setTenantId(TENANT_ID);
        action.setOrgId(orgId);
        action.setStarterId(STARTER_ID);
        action.setInstanceId(instanceId);
        action.setNodeExecutionId(execId);
        action.setActionCode(ACTION_CODE);
        action.setEndpointCode(ENDPOINT_CODE);
        return action;
    }

    /**
     * 构造节点执行记录实体。
     *
     * @param execId   节点执行记录 ID
     * @param nodeId   流程图节点 ID
     * @param nodeType 节点类型
     * @return 节点执行记录实体
     */
    private WfNodeExecutionEntity buildNodeExecution(UUID execId, String nodeId, String nodeType) {
        WfNodeExecutionEntity nodeExec = new WfNodeExecutionEntity();
        nodeExec.setId(execId);
        nodeExec.setTenantId(TENANT_ID);
        nodeExec.setInstanceId(instanceId);
        nodeExec.setNodeId(nodeId);
        nodeExec.setNodeType(nodeType);
        return nodeExec;
    }

    /**
     * 构造按流程定义 ID 与版本号精确匹配的查询条件断言器。
     *
     * @param expectedDefinitionId 期望的流程定义 ID
     * @param expectedVersion      期望的流程版本号
     * @return 精确匹配查询条件的 Mockito 参数匹配器
     */
    private Wrapper<WfDefinitionVersionEntity> versionQuery(UUID expectedDefinitionId, Integer expectedVersion) {
        return argThat(wrapper -> wrapper instanceof LambdaQueryWrapper<?> lq
                // 生成 SQL 片段后 MyBatis-Plus 才会填充参数映射。
                && lq.getSqlSegment().contains("tenant_id =")
                && lq.getSqlSegment().contains("definition_id =")
                && lq.getSqlSegment().contains("version =")
                && lq.getParamNameValuePairs().size() == 3
                && lq.getParamNameValuePairs().containsValue(TENANT_ID)
                && lq.getParamNameValuePairs().containsValue(expectedDefinitionId)
                && lq.getParamNameValuePairs().containsValue(expectedVersion));
    }
}
