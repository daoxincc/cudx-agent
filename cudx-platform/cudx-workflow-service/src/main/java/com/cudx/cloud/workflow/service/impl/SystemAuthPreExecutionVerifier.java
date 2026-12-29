package com.cudx.cloud.workflow.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cudx.cloud.api.system.client.SystemAuthClient;
import com.cudx.cloud.api.system.dto.SystemUserAuthDTO;
import com.cudx.cloud.api.workflow.ai.WorkflowReleaseBundleClient;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.util.Collection;
import java.util.List;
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
 *   <li><b>独立 Agent 实时动作授权</b>：当流程绑定了 Agent（冻结依赖 {@code agentAppId} 或流程图 {@code AI_AGENT} 节点）时，
 *       实时向控制面核验该 Agent 当前处于启用状态且仍持有该动作/端点授权，授权撤销后立即阻断在途动作；</li>
 *   <li>任何客户端缺失、远程调用异常或配置不匹配一律 fail-closed 拒绝，确保零越权外部写入。</li>
 * </ul>
 */
@Slf4j
@Component
public class SystemAuthPreExecutionVerifier implements ControlledActionExecutionGuard.PreExecutionVerifier {

    /** 受控外部动作执行专属权限码（与 init.sql / migrate.sql 种子对齐） */
    public static final String PERM_WORKFLOW_ACTION_EXECUTE = "wf:action:execute";
    private static final String PERM_WILDCARD = "*";

    private final SystemAuthClient systemAuthClient;
    private final WfInstanceMapper instanceMapper;
    private final WfDefinitionVersionMapper versionMapper;
    private final WorkflowReleaseBundleClient releaseBundleClient;
    private final ObjectMapper objectMapper;

    /**
     * 兼容单参构造（仅用户权限校验时使用；未注入实例/版本/Agent 授权客户端时 Agent 校验按 fail-closed 拒绝）。
     */
    public SystemAuthPreExecutionVerifier(SystemAuthClient systemAuthClient) {
        this(systemAuthClient, null, null, null, new ObjectMapper());
    }

    /**
     * 构造完整的执行前实时权限与 Agent 动作授权复核器。
     *
     * @param systemAuthClient    系统内部认证客户端（未装配时按 fail-closed 拒绝）
     * @param instanceMapper      流程实例 Mapper
     * @param versionMapper       流程版本快照 Mapper
     * @param releaseBundleClient 试点发布包与 Agent 实时授权内部客户端
     * @param objectMapper        JSON 序列化器
     */
    @Autowired
    public SystemAuthPreExecutionVerifier(
            @Autowired(required = false) SystemAuthClient systemAuthClient,
            @Autowired(required = false) WfInstanceMapper instanceMapper,
            @Autowired(required = false) WfDefinitionVersionMapper versionMapper,
            @Autowired(required = false) WorkflowReleaseBundleClient releaseBundleClient,
            @Autowired(required = false) ObjectMapper objectMapper
    ) {
        this.systemAuthClient = systemAuthClient;
        this.instanceMapper = instanceMapper;
        this.versionMapper = versionMapper;
        this.releaseBundleClient = releaseBundleClient;
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
    }

    @Override
    public boolean hasRequiredPermission(String tenantId, String userId, String actionCode) {
        if (systemAuthClient == null || userId == null || userId.isBlank()) {
            log.warn("PreExecutionVerifier fail-closed: clientMissing={}, userId={}", systemAuthClient == null, userId);
            return false;
        }
        try {
            R<SystemUserAuthDTO> resp = loadUserAuth(userId.trim());
            if (resp == null || resp.code() != 0 || resp.data() == null) {
                log.warn("PreExecutionVerifier fail-closed: user auth lookup returned empty for userId={}", userId);
                return false;
            }
            SystemUserAuthDTO auth = resp.data();
            if (tenantId != null && !tenantId.isBlank()
                    && auth.tenantId() != null && !auth.tenantId().isBlank()
                    && !tenantId.trim().equals(auth.tenantId().trim())) {
                log.warn("PreExecutionVerifier fail-closed: tenant mismatch userId={} expected={} actual={}",
                        userId, tenantId, auth.tenantId());
                return false;
            }
            if (!isAccountActive(auth.status())) {
                log.warn("PreExecutionVerifier fail-closed: account inactive userId={} status={}", userId, auth.status());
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
                // P0-4：严格区分普通流程发起权限（wf:instance:start）与受控动作执行权限，仅认可执行专属权限或动作级权限
                if (PERM_WILDCARD.equals(p)
                        || PERM_WORKFLOW_ACTION_EXECUTE.equals(p)
                        || (!normalizedActionPerm.isEmpty() && normalizedActionPerm.equals(p))
                        || (!prefixedActionPerm.isEmpty() && prefixedActionPerm.equals(p))) {
                    return true;
                }
            }
            return false;
        } catch (Exception ex) {
            log.warn("PreExecutionVerifier fail-closed due to remote lookup error for userId={}: {}",
                    userId, ex.getMessage());
            return false;
        }
    }

    @Override
    public boolean isAgentAuthorizedForAction(String tenantId, UUID instanceId, String actionCode, String endpointCode) {
        if (instanceId == null || actionCode == null || actionCode.isBlank()
                || endpointCode == null || endpointCode.isBlank()) {
            log.warn("Agent action auth fail-closed: missing required parameters instanceId={} actionCode={}",
                    instanceId, actionCode);
            return false;
        }
        if (instanceMapper == null || versionMapper == null) {
            log.warn("Agent action auth fail-closed: workflow metadata mappers unavailable for instanceId={}", instanceId);
            return false;
        }
        try {
            WfInstanceEntity instance = instanceMapper.selectById(instanceId);
            if (instance == null) {
                log.warn("Agent action auth fail-closed: instance {} not found", instanceId);
                return false;
            }
            String effectiveTenant = tenantId != null && !tenantId.isBlank()
                    ? tenantId.trim()
                    : instance.getTenantId();
            if (effectiveTenant != null && !effectiveTenant.equals(instance.getTenantId())) {
                log.warn("Agent action auth fail-closed: tenant mismatch for instance {}", instanceId);
                return false;
            }

            Map<String, Object> frozen = parseJsonMap(instance.getFrozenDependencies());
            // 1. 若冻结依赖显式声明了 allowedActionCodes，必须命中白名单
            Object allowedRaw = frozen.get("allowedActionCodes");
            if (allowedRaw instanceof Collection<?> allowedList && !allowedList.isEmpty()) {
                boolean inWhitelist = allowedList.stream()
                        .filter(item -> item != null && !String.valueOf(item).isBlank())
                        .anyMatch(item -> actionCode.trim().equals(String.valueOf(item).trim()));
                if (!inWhitelist) {
                    log.warn("Agent action auth fail-closed: actionCode={} not in frozen allowedActionCodes for instance {}",
                            actionCode, instanceId);
                    return false;
                }
            }

            // 2. 加载实例绑定版本的已发布流程图，核验受控节点声明并提取绑定的 Agent ID
            WfDefinitionVersionEntity version = versionMapper.selectOne(
                    new LambdaQueryWrapper<WfDefinitionVersionEntity>()
                            .eq(WfDefinitionVersionEntity::getDefinitionId, instance.getDefinitionId())
                            .eq(WfDefinitionVersionEntity::getVersion, instance.getVersion()));
            if (version == null || version.getGraphJson() == null || version.getGraphJson().isBlank()) {
                log.warn("Agent action auth fail-closed: definition version graph missing for instance {}", instanceId);
                return false;
            }
            WorkflowGraph graph = objectMapper.readValue(version.getGraphJson(), WorkflowGraph.class);
            if (graph == null || graph.nodes() == null || graph.nodes().isEmpty()) {
                return false;
            }
            boolean nodeDeclared = false;
            UUID boundAgentAppId = parseUuid(frozen.get("agentAppId"));
            for (WorkflowGraph.WorkflowNode node : graph.nodes()) {
                Map<String, Object> cfg = node.safeConfig();
                if (boundAgentAppId == null && cfg.get("agentAppId") != null) {
                    boundAgentAppId = parseUuid(cfg.get("agentAppId"));
                }
                String cfgActionCode = cfg.get("controlledActionCode") != null
                        ? String.valueOf(cfg.get("controlledActionCode")).trim()
                        : "";
                String cfgEndpointCode = cfg.get("controlledEndpointCode") != null
                        ? String.valueOf(cfg.get("controlledEndpointCode")).trim()
                        : "";
                if (actionCode.trim().equals(cfgActionCode) && endpointCode.trim().equals(cfgEndpointCode)) {
                    nodeDeclared = true;
                }
            }
            if (!nodeDeclared) {
                log.warn("Agent action auth fail-closed: no node in definition {} v{} authorizes actionCode={} endpointCode={}",
                        instance.getDefinitionId(), instance.getVersion(), actionCode, endpointCode);
                return false;
            }

            // 3. P0-4：独立实时核验绑定 Agent 当前是否仍启用且持有目标动作/端点授权（授权撤销立即阻断在途动作）
            if (boundAgentAppId != null) {
                if (releaseBundleClient == null) {
                    log.warn("Agent action auth fail-closed: releaseBundleClient missing for bound agent {}", boundAgentAppId);
                    return false;
                }
                R<Boolean> authResp = releaseBundleClient.isAgentActionAuthorized(
                        effectiveTenant, boundAgentAppId, actionCode.trim(), endpointCode.trim());
                if (authResp == null || authResp.code() != 0 || !Boolean.TRUE.equals(authResp.data())) {
                    log.warn("Agent action auth fail-closed: agent {} is not authorized for action={} endpoint={}",
                            boundAgentAppId, actionCode, endpointCode);
                    return false;
                }
            }
            return true;
        } catch (Exception ex) {
            log.warn("Agent action auth fail-closed due to error for instance {}: {}", instanceId, ex.getMessage());
            return false;
        }
    }

    @Override
    public String fetchCurrentBizObjectVersion(String tenantId, String actionCode, String bizObjectId) {
        // 默认交由外部业务系统在写入请求中校验 expectedVersion 原子前置条件
        return null;
    }

    private R<SystemUserAuthDTO> loadUserAuth(String userId) {
        try {
            UUID uuid = UUID.fromString(userId);
            return systemAuthClient.loadUserByIdAndOrg(uuid, null, false);
        } catch (IllegalArgumentException ignored) {
            return systemAuthClient.loadUserByUsername(userId);
        }
    }

    private boolean isAccountActive(String status) {
        if (status == null || status.isBlank()) {
            return false;
        }
        String normalized = status.trim().toUpperCase(Locale.ROOT);
        return "ACTIVE".equals(normalized) || "ENABLED".equals(normalized) || "NORMAL".equals(normalized);
    }

    private UUID parseUuid(Object raw) {
        if (raw == null || String.valueOf(raw).isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(String.valueOf(raw).trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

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
