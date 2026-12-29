package com.cudx.cloud.workflow.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cudx.cloud.api.system.client.SystemAuthClient;
import com.cudx.cloud.api.system.dto.SystemUserAuthDTO;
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
 * 基于平台系统服务（{@link SystemAuthClient}）与流程版本契约的受控写动作执行前实时复核器（Wave 1 G1）。
 * <p>
 * 强制 fail-closed 策略：
 * <ul>
 *   <li>当 {@link SystemAuthClient} 不可用、调用异常、用户不存在、跨租户或账号已禁用/锁定时，一律拒绝执行；</li>
 *   <li>当发起人既非管理员且不再持有动作执行所需权限码（{@code wf:action:execute}、{@code wf:instance:start} 或动作专属权限码）时，一律拒绝执行；</li>
 *   <li>同时校验发起流程实例绑定版本及冻结依赖（Agent/发布包契约）是否明确授权本次 {@code actionCode} 与 {@code endpointCode}，
 *       任何不匹配或缺失均 fail-closed 拒绝，确保零越权外部写入。</li>
 * </ul>
 */
@Slf4j
@Component
public class SystemAuthPreExecutionVerifier implements ControlledActionExecutionGuard.PreExecutionVerifier {

    /** 受控外部动作执行专属权限码（与 init.sql / migrate.sql 种子对齐） */
    public static final String PERM_WORKFLOW_ACTION_EXECUTE = "wf:action:execute";
    /** 流程发起基础权限码（与 WorkflowRuntimeController @RequirePermission("wf:instance:start") 对齐） */
    public static final String PERM_WORKFLOW_INSTANCE_START = "wf:instance:start";
    private static final String PERM_WILDCARD = "*";

    private final SystemAuthClient systemAuthClient;
    private final WfInstanceMapper instanceMapper;
    private final WfDefinitionVersionMapper versionMapper;
    private final ObjectMapper objectMapper;

    /**
     * 兼容单参构造（仅用户权限校验时使用；未注入实例/版本 Mapper 时 Agent 授权校验按 fail-closed 拒绝）。
     */
    public SystemAuthPreExecutionVerifier(SystemAuthClient systemAuthClient) {
        this(systemAuthClient, null, null, new ObjectMapper());
    }

    /**
     * 构造基于系统认证内部客户端与流程契约的完整执行前复核器。
     *
     * @param systemAuthClient 系统内部认证客户端（未装配时按 fail-closed 拒绝）
     * @param instanceMapper   流程实例 Mapper
     * @param versionMapper    流程版本快照 Mapper
     * @param objectMapper     JSON 序列化器
     */
    @Autowired
    public SystemAuthPreExecutionVerifier(
            @Autowired(required = false) SystemAuthClient systemAuthClient,
            @Autowired(required = false) WfInstanceMapper instanceMapper,
            @Autowired(required = false) WfDefinitionVersionMapper versionMapper,
            @Autowired(required = false) ObjectMapper objectMapper
    ) {
        this.systemAuthClient = systemAuthClient;
        this.instanceMapper = instanceMapper;
        this.versionMapper = versionMapper;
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
                if (PERM_WILDCARD.equals(p)
                        || PERM_WORKFLOW_ACTION_EXECUTE.equals(p)
                        || PERM_WORKFLOW_INSTANCE_START.equals(p)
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
            if (tenantId != null && !tenantId.isBlank()
                    && !tenantId.trim().equals(instance.getTenantId())) {
                log.warn("Agent action auth fail-closed: tenant mismatch for instance {}", instanceId);
                return false;
            }

            // 1. 若冻结依赖（Agent/发布包契约）显式声明了 allowedActionCodes，必须命中白名单
            Map<String, Object> frozen = parseJsonMap(instance.getFrozenDependencies());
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

            // 2. 核验当前实例绑定版本的已发布流程图中确实存在声明相同 controlledActionCode 与 controlledEndpointCode 的受控节点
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
            for (WorkflowGraph.WorkflowNode node : graph.nodes()) {
                Map<String, Object> cfg = node.safeConfig();
                String cfgActionCode = cfg.get("controlledActionCode") != null
                        ? String.valueOf(cfg.get("controlledActionCode")).trim()
                        : "";
                String cfgEndpointCode = cfg.get("controlledEndpointCode") != null
                        ? String.valueOf(cfg.get("controlledEndpointCode")).trim()
                        : "";
                if (actionCode.trim().equals(cfgActionCode) && endpointCode.trim().equals(cfgEndpointCode)) {
                    return true;
                }
            }
            log.warn("Agent action auth fail-closed: no node in definition {} v{} authorizes actionCode={} endpointCode={}",
                    instance.getDefinitionId(), instance.getVersion(), actionCode, endpointCode);
            return false;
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
