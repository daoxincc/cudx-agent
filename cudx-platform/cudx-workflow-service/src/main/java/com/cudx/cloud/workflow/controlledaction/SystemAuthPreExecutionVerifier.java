package com.cudx.cloud.workflow.controlledaction;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cudx.cloud.api.system.client.SystemAuthClient;
import com.cudx.cloud.api.system.dto.SystemUserAuthDTO;
import com.cudx.cloud.api.workflow.ai.WorkflowReleaseBundleClient;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 基于平台系统服务（{@link SystemAuthClient}）与控制面 Agent 实时授权契约（{@link WorkflowReleaseBundleClient}）
 * 的受控写动作执行前实时复核器（Wave 1 G1 P0）。
 * <p>
 * 强制 fail-closed 策略：
 * <ul>
 *   <li><b>独立用户执行权限</b>：仅认可管理员、通配符 {@code *}、受控动作专属权限 {@code wf:action:execute}
 *       或动作级权限码（{@code <actionCode>} / {@code wf:action:<actionCode>}）；普通流程发起权限
 *       {@code wf:instance:start} 不再满足执行侧复核；</li>
 *   <li><b>独立 Agent 实时动作授权（含 {@code agentAppId} 与 {@code agentAppCode}，精准归属提出动作的 Agent）</b>：
 *       优先取生效发布包冻结的 {@code agentAppId}，其次从实例 {@code AI_AGENT} 节点实际执行记录或审批节点
 *       {@code sourceAgentNodeId} 精准定位提出本次动作的 Agent；若图中存在多个 {@code AI_AGENT} 节点但无法唯一归属，
 *       一律 fail-closed 拒绝；只要存在 {@code agentAppId} 或 {@code agentAppCode}，强制实时向控制面核验其当前启用与授权状态。</li>
 * </ul>
 */
@Slf4j
@Component
public class SystemAuthPreExecutionVerifier implements ControlledActionExecutionGuard.PreExecutionVerifier {

    /** 受控外部动作执行专属权限码（与 init.sql 种子对齐） */
    public static final String PERM_WORKFLOW_ACTION_EXECUTE = "wf:action:execute";
    private static final String PERM_WILDCARD = "*";

    private final SystemAuthClient systemAuthClient;
    private final WfInstanceMapper instanceMapper;
    private final WfDefinitionVersionMapper versionMapper;
    private final WfNodeExecutionMapper nodeExecutionMapper;
    private final WorkflowReleaseBundleClient releaseBundleClient;
    private final ObjectMapper objectMapper;

    /**
     * 兼容单参构造（仅用户权限校验时使用；未注入实例/版本/Agent 授权客户端时 Agent 校验按 fail-closed 拒绝）。
     */
    public SystemAuthPreExecutionVerifier(SystemAuthClient systemAuthClient) {
        this(systemAuthClient, null, null, null, null, new ObjectMapper());
    }

    /**
     * 兼容 5 参构造（既有单测使用）。
     */
    public SystemAuthPreExecutionVerifier(
            SystemAuthClient systemAuthClient,
            WfInstanceMapper instanceMapper,
            WfDefinitionVersionMapper versionMapper,
            WorkflowReleaseBundleClient releaseBundleClient,
            ObjectMapper objectMapper
    ) {
        this(systemAuthClient, instanceMapper, versionMapper, null, releaseBundleClient, objectMapper);
    }

    /**
     * 构造完整的执行前实时权限与 Agent 动作授权复核器。
     */
    @Autowired
    public SystemAuthPreExecutionVerifier(
            @Autowired(required = false) SystemAuthClient systemAuthClient,
            @Autowired(required = false) WfInstanceMapper instanceMapper,
            @Autowired(required = false) WfDefinitionVersionMapper versionMapper,
            @Autowired(required = false) WfNodeExecutionMapper nodeExecutionMapper,
            @Autowired(required = false) WorkflowReleaseBundleClient releaseBundleClient,
            @Autowired(required = false) ObjectMapper objectMapper
    ) {
        this.systemAuthClient = systemAuthClient;
        this.instanceMapper = instanceMapper;
        this.versionMapper = versionMapper;
        this.nodeExecutionMapper = nodeExecutionMapper;
        this.releaseBundleClient = releaseBundleClient;
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
    }

    /**
     * 校验用户在指定租户与组织下当前是否仍具备执行指定受控动作的权限。
     *
     * @param tenantId   目标动作租户 ID
     * @param userId     原发起人用户 ID（UUID）或兼容用户名
     * @param actionCode 受控动作编码
     * @param orgId      目标动作所属组织 ID
     * @return 校验通过返回 {@code true}，参数缺失、身份/租户/组织不匹配或远程异常一律按 fail-closed 返回 {@code false}
     */
    @Override
    public boolean hasRequiredPermission(String tenantId, String userId, String actionCode, UUID orgId) {
        if (systemAuthClient == null
                || tenantId == null || tenantId.isBlank()
                || orgId == null
                || userId == null || userId.isBlank()) {
            log.warn("执行前权限复核按 fail-closed 拒绝：客户端或目标租户/组织/用户参数缺失，clientMissing={} tenantId={} orgId={} userId={}",
                    systemAuthClient == null, tenantId, orgId, userId);
            return false;
        }
        String expectedTenant = tenantId.trim();
        String expectedUser = userId.trim();
        UUID targetUserId = parseUuid(expectedUser);
        // UUID.fromString 也接受缩写，不能把非规范标识解释成其他用户的主键。
        if (targetUserId != null && !targetUserId.toString().equalsIgnoreCase(expectedUser)) {
            return false;
        }
        try {
            // UUID 用户固定以 strict=false 查询目标组织权限，禁止触发用户组织切换；查询异常绝不降级用户名
            R<SystemUserAuthDTO> resp = targetUserId != null
                    ? systemAuthClient.loadUserByIdAndOrg(targetUserId, orgId, false)
                    : systemAuthClient.loadUserByUsername(expectedUser);
            if (resp == null || resp.code() != 0 || resp.data() == null) {
                log.warn("执行前权限复核按 fail-closed 拒绝：用户鉴权查询返回为空，userId={} orgId={}", expectedUser, orgId);
                return false;
            }
            SystemUserAuthDTO auth = resp.data();
            // 即使管理员也必须先核验返回身份、租户与激活组织精确一致，杜绝跨组织回退或错人越权
            if (!matchesExpectedIdentity(auth, targetUserId, expectedUser)) {
                log.warn("执行前权限复核按 fail-closed 拒绝：返回用户身份与目标不匹配，expectedUser={} actualId={} actualUsername={}",
                        expectedUser, auth.id(), auth.username());
                return false;
            }
            if (!expectedTenant.equals(auth.tenantId())) {
                log.warn("执行前权限复核按 fail-closed 拒绝：租户不匹配或缺失，userId={} expectedTenant={} actualTenant={}",
                        expectedUser, expectedTenant, auth.tenantId());
                return false;
            }
            if (!orgId.equals(auth.activeOrgId())) {
                log.warn("执行前权限复核按 fail-closed 拒绝：激活组织不匹配或发生跨组织回退，userId={} expectedOrgId={} actualOrgId={}",
                        expectedUser, orgId, auth.activeOrgId());
                return false;
            }
            if (!isAccountActive(auth.status())) {
                log.warn("执行前权限复核按 fail-closed 拒绝：账号非启用状态，userId={} status={}", expectedUser, auth.status());
                return false;
            }
            if (auth.isAdmin()) {
                return true;
            }
            List<String> perms = auth.permissions();
            if (perms == null || perms.isEmpty()) {
                return false;
            }
            String normalizedActionPerm = actionCode != null && !actionCode.isBlank()
                    ? actionCode.trim()
                    : "";
            String prefixedActionPerm = !normalizedActionPerm.isEmpty()
                    ? "wf:action:" + normalizedActionPerm
                    : "";
            for (String perm : perms) {
                if (perm == null || perm.isBlank()) {
                    continue;
                }
                String p = perm.trim();
                if (PERM_WILDCARD.equals(p)
                        || PERM_WORKFLOW_ACTION_EXECUTE.equals(p)
                        || (!normalizedActionPerm.isEmpty() && normalizedActionPerm.equals(p))
                        || (!prefixedActionPerm.isEmpty() && prefixedActionPerm.equals(p))) {
                    return true;
                }
            }
            return false;
        } catch (Exception ex) {
            log.warn("执行前权限复核因远程鉴权查询异常按 fail-closed 拒绝，userId={} orgId={}，原因：{}",
                    expectedUser, orgId, ex.getMessage());
            return false;
        }
    }

    /**
     * 来源 Agent 解析结果。
     *
     * @param agentAppId   来源 Agent 应用 ID
     * @param agentAppCode 来源 Agent 应用编码
     * @param ambiguous    是否存在无法唯一归属的多 Agent 歧义
     */
    private record ResolvedAgentRef(UUID agentAppId, String agentAppCode, boolean ambiguous) {
        /**
         * 判断是否解析出有效的来源 Agent 标识。
         *
         * @return 包含应用 ID 或非空应用编码时返回 {@code true}
         */
        boolean hasIdentity() {
            return agentAppId != null || (agentAppCode != null && !agentAppCode.isBlank());
        }
    }

    /**
     * Agent 动作实时授权校验上下文。
     *
     * @param tenantId     目标租户 ID
     * @param instanceId   流程实例 ID
     * @param actionCode   受控动作编码
     * @param endpointCode 目标写端点编码
     * @param boundAction  已绑定的受控动作实体（旧四参数入口为 {@code null}）
     */
    private record AgentActionAuthContext(
            String tenantId,
            UUID instanceId,
            String actionCode,
            String endpointCode,
            WfControlledActionEntity boundAction
    ) {
    }

    @Override
    public boolean isAgentAuthorizedForAction(WfControlledActionEntity action) {
        if (action == null) {
            return false;
        }
        return verifyAgentActionAuthorization(new AgentActionAuthContext(
                action.getTenantId(),
                action.getInstanceId(),
                action.getActionCode(),
                action.getEndpointCode(),
                action
        ));
    }

    @Override
    public boolean isAgentAuthorizedForAction(String tenantId, UUID instanceId, String actionCode, String endpointCode) {
        return verifyAgentActionAuthorization(new AgentActionAuthContext(
                tenantId,
                instanceId,
                actionCode,
                endpointCode,
                null
        ));
    }

    /**
     * 执行 Agent 动作实时授权校验：依次校验实例/动作上下文一致性、节点执行绑定、冻结白名单、
     * 流程图唯一审批节点声明及控制面 Agent 实时授权。
     *
     * @param context Agent 动作实时授权校验上下文
     * @return 校验通过返回 {@code true}，任意环节异常或不确定均按 fail-closed 返回 {@code false}
     */
    private boolean verifyAgentActionAuthorization(AgentActionAuthContext context) {
        if (isBlank(context.tenantId())
                || context.instanceId() == null
                || isBlank(context.actionCode())
                || isBlank(context.endpointCode())) {
            log.warn("Agent 动作授权按 fail-closed 拒绝：缺少必要参数，instanceId={} actionCode={}",
                    context.instanceId(), context.actionCode());
            return false;
        }
        UUID instanceId = context.instanceId();
        String normalizedActionCode = context.actionCode().trim();
        String normalizedEndpointCode = context.endpointCode().trim();
        if (instanceMapper == null || versionMapper == null) {
            log.warn("Agent 动作授权按 fail-closed 拒绝：流程元数据 Mapper 未装配，instanceId={}", instanceId);
            return false;
        }
        WfControlledActionEntity boundAction = context.boundAction();
        if (boundAction != null && !hasRequiredBoundActionContext(boundAction)) {
            return false;
        }
        try {
            WfInstanceEntity instance = instanceMapper.selectById(instanceId);
            if (instance == null) {
                log.warn("Agent 动作授权按 fail-closed 拒绝：流程实例不存在，instanceId={}", instanceId);
                return false;
            }
            if (!matchesInstanceContext(context, instance)) {
                return false;
            }
            String effectiveTenant = context.tenantId();

            // 实体入口必须按 nodeExecutionId 精确加载并校验绑定审批节点，杜绝借用同图其他节点声明
            String boundNodeId = null;
            if (boundAction != null) {
                boundNodeId = loadBoundApprovalNodeId(boundAction, effectiveTenant);
                if (boundNodeId == null) {
                    return false;
                }
            }

            Map<String, Object> frozen = parseJsonMap(instance.getFrozenDependencies());
            // 1. 若冻结依赖显式声明了 allowedActionCodes，必须命中白名单
            Object allowedRaw = frozen.get("allowedActionCodes");
            if (allowedRaw instanceof Collection<?> allowedList && !allowedList.isEmpty()) {
                boolean inWhitelist = allowedList.stream()
                        .filter(item -> item != null && !String.valueOf(item).isBlank())
                        .anyMatch(item -> normalizedActionCode.equals(String.valueOf(item).trim()));
                if (!inWhitelist) {
                    log.warn("Agent 动作授权按 fail-closed 拒绝：actionCode={} 不在实例冻结白名单 allowedActionCodes 中，instanceId={}",
                            normalizedActionCode, instanceId);
                    return false;
                }
            }

            // 2. 加载实例绑定版本的已发布流程图，核验唯一合法的 APPROVAL 受控节点声明
            if (instance.getDefinitionId() == null || instance.getVersion() == null) {
                log.warn("Agent 动作授权按 fail-closed 拒绝：流程实例缺少定义版本引用，instanceId={}", instanceId);
                return false;
            }
            WfDefinitionVersionEntity version = versionMapper.selectOne(
                    new LambdaQueryWrapper<WfDefinitionVersionEntity>()
                            .eq(WfDefinitionVersionEntity::getTenantId, effectiveTenant)
                            .eq(WfDefinitionVersionEntity::getDefinitionId, instance.getDefinitionId())
                            .eq(WfDefinitionVersionEntity::getVersion, instance.getVersion()));
            if (version == null || version.getGraphJson() == null || version.getGraphJson().isBlank()) {
                log.warn("Agent 动作授权按 fail-closed 拒绝：实例绑定版本流程图缺失，instanceId={}", instanceId);
                return false;
            }
            WorkflowGraph graph = objectMapper.readValue(version.getGraphJson(), WorkflowGraph.class);
            if (graph == null || graph.nodes() == null || graph.nodes().isEmpty()) {
                return false;
            }
            List<WorkflowGraph.WorkflowNode> aiAgentNodes = new ArrayList<>();
            for (WorkflowGraph.WorkflowNode node : graph.nodes()) {
                if (node != null && WorkflowNodeType.AI_AGENT.name().equalsIgnoreCase(node.type())) {
                    aiAgentNodes.add(node);
                }
            }
            WorkflowGraph.WorkflowNode matchedApprovalNode = resolveMatchedApprovalNode(
                    graph.nodes(), boundNodeId, normalizedActionCode, normalizedEndpointCode);
            if (matchedApprovalNode == null) {
                log.warn("Agent 动作授权按 fail-closed 拒绝：流程定义 {} v{} 未找到唯一合法审批节点声明，boundNodeId={} actionCode={} endpointCode={}",
                        instance.getDefinitionId(), instance.getVersion(), boundNodeId, normalizedActionCode, normalizedEndpointCode);
                return false;
            }

            // 3. P0-4：优先按动作创建时固化的来源 Agent 复核（杜绝并行多 Agent 串权），未固化且多 Agent 歧义时 fail-closed
            ResolvedAgentRef agentRef = resolveProposingAgent(boundAction, frozen, matchedApprovalNode, aiAgentNodes);
            if (agentRef.ambiguous()) {
                log.warn("Agent 动作授权按 fail-closed 拒绝：无法确定唯一有效的来源智能体，instanceId={}",
                        instanceId);
                return false;
            }
            if (agentRef.hasIdentity()) {
                if (releaseBundleClient == null) {
                    log.warn("Agent 动作授权按 fail-closed 拒绝：releaseBundleClient 未装配，agentId={} agentCode={}",
                            agentRef.agentAppId(), agentRef.agentAppCode());
                    return false;
                }
                R<Boolean> authResp = releaseBundleClient.isAgentActionAuthorized(
                        effectiveTenant, agentRef.agentAppId(), agentRef.agentAppCode(),
                        normalizedActionCode, normalizedEndpointCode);
                if (authResp == null || authResp.code() != 0 || !Boolean.TRUE.equals(authResp.data())) {
                    log.warn("Agent 动作授权按 fail-closed 拒绝：Agent（id={}, code={}）未获授权执行 action={} endpoint={}",
                            agentRef.agentAppId(), agentRef.agentAppCode(), normalizedActionCode, normalizedEndpointCode);
                    return false;
                }
            }
            return true;
        } catch (Exception ex) {
            log.warn("Agent 动作授权因异常按 fail-closed 拒绝，instanceId={}，原因：{}", instanceId, ex.getMessage());
            return false;
        }
    }

    /**
     * 校验实体入口下受控动作自身及节点执行 Mapper 依赖是否完备。
     *
     * @param boundAction 已绑定的受控动作实体
     * @return 必要字段与 Mapper 均完备时返回 {@code true}，否则返回 {@code false}
     */
    private boolean hasRequiredBoundActionContext(WfControlledActionEntity boundAction) {
        if (nodeExecutionMapper == null) {
            log.warn("Agent 动作授权按 fail-closed 拒绝：节点执行 Mapper 未装配，instanceId={}",
                    boundAction.getInstanceId());
            return false;
        }
        if (boundAction.getNodeExecutionId() == null) {
            log.warn("Agent 动作授权按 fail-closed 拒绝：受控动作缺少绑定节点执行 ID，instanceId={}",
                    boundAction.getInstanceId());
            return false;
        }
        if (isBlank(boundAction.getTenantId())
                || boundAction.getOrgId() == null
                || isBlank(boundAction.getStarterId())) {
            log.warn("Agent 动作授权按 fail-closed 拒绝：受控动作缺少租户/组织/发起人绑定信息，instanceId={}",
                    boundAction.getInstanceId());
            return false;
        }
        return true;
    }

    /**
     * 校验流程实例与当前授权请求（实体入口含租户、实例、组织、发起人）是否严格一致。
     *
     * @param context  Agent 动作授权校验上下文
     * @param instance 已加载的流程实例实体
     * @return 一致返回 {@code true}，否则返回 {@code false}
     */
    private boolean matchesInstanceContext(AgentActionAuthContext context, WfInstanceEntity instance) {
        if (!context.instanceId().equals(instance.getId()) || !context.tenantId().equals(instance.getTenantId())) {
            log.warn("流程实例或租户不匹配，拒绝动作授权，instanceId={}", context.instanceId());
            return false;
        }
        WfControlledActionEntity action = context.boundAction();
        if (action != null && (!action.getOrgId().equals(instance.getOrgId())
                || !action.getStarterId().equals(instance.getStarterId()))) {
            log.warn("流程实例组织或发起人与动作不一致，拒绝动作授权，instanceId={}", context.instanceId());
            return false;
        }
        return true;
    }

    /**
     * 按受控动作的 {@code nodeExecutionId} 精确加载并校验绑定节点执行记录。
     *
     * @param boundAction     已绑定的受控动作实体
     * @param effectiveTenant 已校验一致的有效租户 ID
     * @return 校验通过返回非空流程图节点 ID，否则返回 {@code null}
     */
    private String loadBoundApprovalNodeId(WfControlledActionEntity boundAction, String effectiveTenant) {
        UUID nodeExecutionId = boundAction.getNodeExecutionId();
        WfNodeExecutionEntity nodeExecution = nodeExecutionMapper.selectById(nodeExecutionId);
        if (nodeExecution == null) {
            log.warn("Agent 动作授权按 fail-closed 拒绝：关联节点执行记录不存在，nodeExecutionId={} instanceId={}",
                    nodeExecutionId, boundAction.getInstanceId());
            return null;
        }
        if (!nodeExecutionId.equals(nodeExecution.getId())) {
            log.warn("Agent 动作授权按 fail-closed 拒绝：节点执行记录 ID 不一致，expectedId={} actualId={}",
                    nodeExecutionId, nodeExecution.getId());
            return null;
        }
        if (isBlank(nodeExecution.getTenantId()) || !effectiveTenant.equals(nodeExecution.getTenantId())) {
            log.warn("Agent 动作授权按 fail-closed 拒绝：节点执行记录租户不匹配，nodeExecutionId={} instanceId={}",
                    nodeExecutionId, boundAction.getInstanceId());
            return null;
        }
        if (!boundAction.getInstanceId().equals(nodeExecution.getInstanceId())) {
            log.warn("Agent 动作授权按 fail-closed 拒绝：节点执行记录所属实例不匹配，nodeExecutionId={} expectedInstanceId={} actualInstanceId={}",
                    nodeExecutionId, boundAction.getInstanceId(), nodeExecution.getInstanceId());
            return null;
        }
        if (!isApprovalNodeType(nodeExecution.getNodeType())) {
            log.warn("Agent 动作授权按 fail-closed 拒绝：节点执行记录非审批节点类型，nodeExecutionId={} nodeType={}",
                    nodeExecutionId, nodeExecution.getNodeType());
            return null;
        }
        if (isBlank(nodeExecution.getNodeId())) {
            log.warn("Agent 动作授权按 fail-closed 拒绝：节点执行记录缺少流程图节点 ID，nodeExecutionId={}",
                    nodeExecutionId);
            return null;
        }
        return nodeExecution.getNodeId();
    }

    /**
     * 在流程图中定位并校验唯一合法的受控审批节点声明。
     * <p>
     * 实体入口仅允许 {@code boundNodeId} 在流程图中对应唯一 {@code APPROVAL} 节点且同时匹配动作与端点，
     * 禁止借用同图其他节点声明；旧四参数无绑定入口仅允许图中唯一一个 {@code APPROVAL} 节点匹配动作与端点，
     * 多节点重复声明或无合法审批节点一律按 fail-closed 拒绝。
     *
     * @param nodes                  流程图全部节点列表
     * @param boundNodeId            实体入口绑定的流程图节点 ID（无绑定时为 {@code null}）
     * @param normalizedActionCode   规范化后的受控动作编码
     * @param normalizedEndpointCode 规范化后的目标写端点编码
     * @return 唯一匹配的审批节点定义，不匹配或存在歧义时返回 {@code null}
     */
    private WorkflowGraph.WorkflowNode resolveMatchedApprovalNode(
            List<WorkflowGraph.WorkflowNode> nodes,
            String boundNodeId,
            String normalizedActionCode,
            String normalizedEndpointCode
    ) {
        WorkflowGraph.WorkflowNode matched = null;
        Set<String> seen = new HashSet<>();
        for (WorkflowGraph.WorkflowNode node : nodes) {
            // 审批节点和来源 Agent 均通过节点 ID 引用，重复 ID 无法唯一定位。
            if (node == null || isBlank(node.id()) || !seen.add(node.id())) {
                return null;
            }
            if (boundNodeId != null && !boundNodeId.equals(node.id())) {
                continue;
            }
            if (isApprovalNodeType(node.type())
                    && matchesControlledDeclaration(node, normalizedActionCode, normalizedEndpointCode)) {
                if (matched != null) {
                    return null;
                }
                matched = node;
            }
        }
        return matched;
    }

    /**
     * 判断节点配置是否同时声明了目标受控动作编码与写端点编码。
     *
     * @param node                   流程图节点定义
     * @param normalizedActionCode   规范化后的受控动作编码
     * @param normalizedEndpointCode 规范化后的目标写端点编码
     * @return 动作与端点同时匹配返回 {@code true}
     */
    private boolean matchesControlledDeclaration(
            WorkflowGraph.WorkflowNode node,
            String normalizedActionCode,
            String normalizedEndpointCode
    ) {
        Map<String, Object> cfg = node.safeConfig();
        String cfgActionCode = asTrimmedString(cfg.get("controlledActionCode"));
        String cfgEndpointCode = asTrimmedString(cfg.get("controlledEndpointCode"));
        return normalizedActionCode.equals(cfgActionCode) && normalizedEndpointCode.equals(cfgEndpointCode);
    }

    /**
     * 判断节点类型是否为审批节点（{@link WorkflowNodeType#APPROVAL}）。
     *
     * @param nodeType 节点类型字符串
     * @return 为审批节点类型返回 {@code true}
     */
    private boolean isApprovalNodeType(String nodeType) {
        return nodeType != null && WorkflowNodeType.APPROVAL.name().equalsIgnoreCase(nodeType);
    }

    /**
     * 判断字符串是否为 {@code null} 或全空白。
     *
     * @param value 待判断字符串
     * @return 为 {@code null} 或空白返回 {@code true}
     */
    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /**
     * 按确定性优先级定位提出本次受控动作的 Agent（严禁按时间倒序猜“最近启动的 Agent”，杜绝并行分支串权）：
     * <ol>
     *   <li>受控动作创建时固化的 {@code source_agent_app_id} / {@code source_agent_app_code}；</li>
     *   <li>生效发布包冻结的唯一 {@code agentAppId} / {@code agentAppCode}；</li>
     *   <li>审批节点显式声明的 {@code sourceAgentNodeId} 对应的 {@code AI_AGENT} 节点；</li>
     *   <li>流程图中唯一的 {@code AI_AGENT} 节点（若存在多个且未固化来源，标记 {@code ambiguous=true} 按 fail-closed 拒绝）。</li>
     * </ol>
     *
     * @param boundAction  已绑定的受控动作实体（可为 null）
     * @param frozen       流程实例启动时冻结的依赖快照映射
     * @param approvalNode 匹配当前受控动作的审批节点定义
     * @param aiAgentNodes 流程图中全部 AI_AGENT 节点列表
     * @return 定位到的来源 Agent 引用及歧义标识
     */
    private ResolvedAgentRef resolveProposingAgent(
            WfControlledActionEntity boundAction,
            Map<String, Object> frozen,
            WorkflowGraph.WorkflowNode approvalNode,
            List<WorkflowGraph.WorkflowNode> aiAgentNodes
    ) {
        if (boundAction != null) {
            UUID boundId = boundAction.getSourceAgentAppId();
            String boundCode = asTrimmedString(boundAction.getSourceAgentAppCode());
            if (boundId != null || !boundCode.isEmpty()) {
                return new ResolvedAgentRef(boundId, boundCode.isEmpty() ? null : boundCode, false);
            }
        }

        UUID frozenAgentId = parseUuid(frozen.get("agentAppId"));
        String frozenAgentCode = asTrimmedString(frozen.get("agentAppCode"));
        if (frozenAgentId != null || !frozenAgentCode.isEmpty()) {
            return new ResolvedAgentRef(frozenAgentId, frozenAgentCode.isEmpty() ? null : frozenAgentCode, false);
        }

        String sourceAgentNodeId = asTrimmedString(approvalNode.safeConfig().get("sourceAgentNodeId"));
        if (!sourceAgentNodeId.isEmpty()) {
            for (WorkflowGraph.WorkflowNode agentNode : aiAgentNodes) {
                if (sourceAgentNodeId.equals(agentNode.id())) {
                    return extractAgentRefFromNode(agentNode);
                }
            }
            return new ResolvedAgentRef(null, null, true);
        }

        if (aiAgentNodes.isEmpty()) {
            return new ResolvedAgentRef(null, null, false);
        }
        if (aiAgentNodes.size() == 1) {
            return extractAgentRefFromNode(aiAgentNodes.getFirst());
        }
        // 多 Agent 并行流程既未在动作创建时固化来源、也未在发布包或审批节点绑定唯一 Agent -> 严禁猜测，直接 fail-closed
        return new ResolvedAgentRef(null, null, true);
    }

    /**
     * 从单个 AI_AGENT 节点配置中提取 Agent 应用 ID 与编码。
     *
     * @param node AI_AGENT 流程节点
     * @return 解析得到的 Agent 引用信息
     */
    private ResolvedAgentRef extractAgentRefFromNode(WorkflowGraph.WorkflowNode node) {
        Map<String, Object> cfg = node.safeConfig();
        UUID id = parseUuid(cfg.get("agentAppId"));
        String code = asTrimmedString(cfg.get("agentAppCode"));
        // 已定位 AI 节点却没有可核验的身份，不能按纯人工流程处理。
        return new ResolvedAgentRef(id, code.isEmpty() ? null : code, id == null && code.isEmpty());
    }

    @Override
    public String fetchCurrentBizObjectVersion(String tenantId, String actionCode, String bizObjectId) {
        // 默认交由外部业务系统在写入请求中校验 expectedVersion 原子前置条件
        return null;
    }

    /**
     * 核验鉴权接口返回的用户身份与目标发起人精确一致：
     * UUID 路径要求返回 {@code id} 精确相等；用户名兼容路径要求非空返回 {@code id} 且 {@code username} 精确相等。
     *
     * @param auth         鉴权接口返回的用户快照
     * @param targetUserId 目标用户 UUID（用户名兼容路径为 {@code null}）
     * @param expectedUser 目标用户标识（UUID 字符串或用户名）
     * @return 身份核验一致返回 {@code true}，否则返回 {@code false}
     */
    private boolean matchesExpectedIdentity(SystemUserAuthDTO auth, UUID targetUserId, String expectedUser) {
        if (targetUserId != null) {
            return targetUserId.equals(auth.id());
        }
        return auth.id() != null && expectedUser.equals(auth.username());
    }

    /**
     * 判断账号状态是否为可用启用态（ACTIVE / ENABLED / NORMAL）。
     *
     * @param status 账号状态字符串
     * @return 账号处于启用状态返回 {@code true}
     */
    private boolean isAccountActive(String status) {
        if (status == null || status.isBlank()) {
            return false;
        }
        String normalized = status.trim().toUpperCase(Locale.ROOT);
        return "ACTIVE".equals(normalized) || "ENABLED".equals(normalized) || "NORMAL".equals(normalized);
    }

    /**
     * 将对象安全转换为去除首尾空白的字符串，空值返回空字符串。
     *
     * @param raw 原始对象
     * @return 规范化后的字符串
     */
    private String asTrimmedString(Object raw) {
        return raw != null ? String.valueOf(raw).trim() : "";
    }

    /**
     * 将对象安全解析为 UUID，格式非法或为空时返回 {@code null}。
     *
     * @param raw 原始对象
     * @return 解析后的 UUID，失败返回 {@code null}
     */
    private UUID parseUuid(Object raw) {
        if (raw == null || String.valueOf(raw).isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(String.valueOf(raw).trim());
        } catch (IllegalArgumentException ex) {
            log.debug("标识不是有效的 UUID");
            return null;
        }
    }

    /**
     * 将 JSON 字符串安全解析为键值映射，解析失败时返回空映射。
     *
     * @param json JSON 字符串
     * @return 解析后的键值映射
     */
    private Map<String, Object> parseJsonMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {});
            return parsed != null ? parsed : Map.of();
        } catch (Exception ex) {
            return Map.of();
        }
    }
}
