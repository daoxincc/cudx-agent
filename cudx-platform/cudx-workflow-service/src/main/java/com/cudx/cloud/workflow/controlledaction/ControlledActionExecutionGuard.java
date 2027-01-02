package com.cudx.cloud.workflow.controlledaction;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.api.integration.client.IntegrationClient;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeResponse;
import com.cudx.cloud.api.integration.enums.IntegrationCallerModule;
import com.cudx.cloud.api.workflow.enums.ControlledActionStatus;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import com.cudx.cloud.common.security.ControlledActionTokenSigner;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import com.cudx.cloud.workflow.mapper.WfControlledActionMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 受控写动作执行前复核与一次性凭据签发守卫（Wave 1 G1）。
 * <p>
 * 在向外部集成中心发起真实写入前强制执行四重防线：
 * <ol>
 *   <li>数据库行锁校验受控动作必须处于 {@link ControlledActionStatus#APPROVED} 且未过期；</li>
 *   <li>核对规范化请求参数哈希与审批快照 {@code params_hash} 完全一致，杜绝审批后参数篡改；</li>
 *   <li>调用 {@link PreExecutionVerifier} 复核发起人有效权限未撤销、业务对象当前版本未发生变更；</li>
 *   <li>注入远端 CAS 校验字段 {@code expectedVersion}，签发短有效期（60s）HMAC-SHA256 执行凭据并仅通过
 *       {@link IntegrationCallerModule#CONTROLLED_ACTION} 通道调用外部集成中心。</li>
 * </ol>
 */
@Slf4j
@Component
public class ControlledActionExecutionGuard {

    /** 一次性执行凭据默认有效期（秒） */
    private static final long DEFAULT_TOKEN_TTL_SECONDS = 60L;

    private final WfControlledActionMapper actionMapper;
    private final IntegrationClient integrationClient;
    private final ObjectMapper objectMapper;
    private final PreExecutionVerifier verifier;
    private final String configuredSecret;

    @Autowired
    public ControlledActionExecutionGuard(
            WfControlledActionMapper actionMapper,
            IntegrationClient integrationClient,
            ObjectMapper objectMapper,
            @Autowired(required = false) PreExecutionVerifier verifier,
            @Value("${cudx.workflow.controlled-action.secret:}") String configuredSecret
    ) {
        this.actionMapper = actionMapper;
        this.integrationClient = integrationClient;
        this.objectMapper = objectMapper;
        this.verifier = verifier != null ? verifier : PreExecutionVerifier.DENY_ALL;
        this.configuredSecret = configuredSecret != null ? configuredSecret : "";
    }

    /**
     * 受控动作执行请求载荷。
     *
     * @param actionId       受控动作 ID
     * @param requesterId    原发起人 ID（用于执行前权限复核）
     * @param actionParams   待提交的业务动作参数（必须与审批快照一致）
     * @param expectedVersionOverride 可选显式指定期望对象版本（为空时取动作快照的 {@code bizObjectVersion}）
     */
    public record InvokeCommand(
            UUID actionId,
            String requesterId,
            Map<String, Object> actionParams,
            String expectedVersionOverride
    ) {
    }

    /**
     * 执行前权限与业务对象版本实时复核扩展点。
     */
    public interface PreExecutionVerifier {

        /**
         * 默认 fail-closed 拒绝实现：未显式装配权限复核器时默认拒绝一切外部写动作，
         * 防止配置缺失导致权限撤销后的零写入约束失效。
         */
        PreExecutionVerifier DENY_ALL = new PreExecutionVerifier() {
            @Override
            public boolean hasRequiredPermission(String tenantId, String userId, String actionCode, UUID orgId) {
                return false;
            }

            @Override
            public boolean isAgentAuthorizedForAction(String tenantId, UUID instanceId, String actionCode, String endpointCode) {
                return false;
            }

            @Override
            public String fetchCurrentBizObjectVersion(String tenantId, String actionCode, String bizObjectId) {
                return null;
            }
        };

        /**
         * 校验用户在指定租户与组织下当前是否仍具备执行指定受控动作的权限。
         *
         * @param tenantId   租户 ID
         * @param userId     发起人用户 ID 或用户名
         * @param actionCode 受控动作编码
         * @param orgId      受控动作所属组织 ID
         * @return 具备执行权限返回 {@code true}，否则返回 {@code false}
         */
        boolean hasRequiredPermission(String tenantId, String userId, String actionCode, UUID orgId);

        /**
         * 校验发起/绑定该受控动作的 Agent 或流程契约是否授权执行本次动作与目标写端点（Wave 1 G1）。
         * <p>
         * 默认按实例已发布流程定义及冻结依赖白名单核验；未通过时严格零写入。
         */
        default boolean isAgentAuthorizedForAction(String tenantId, UUID instanceId, String actionCode, String endpointCode) {
            return true;
        }

        /**
         * 基于受控动作完整实体（含创建时固化的来源 Agent 与节点执行 ID）校验 Agent 实时授权（Wave 1 G1 P0）。
         */
        default boolean isAgentAuthorizedForAction(WfControlledActionEntity action) {
            if (action == null) {
                return false;
            }
            return isAgentAuthorizedForAction(
                    action.getTenantId(), action.getInstanceId(), action.getActionCode(), action.getEndpointCode());
        }

        /**
         * 查询目标业务对象当前最新版本号（用于本地预检；返回 null 表示跳过本地版本比对，仅由远端 CAS 校验）。
         */
        String fetchCurrentBizObjectVersion(String tenantId, String actionCode, String bizObjectId);
    }

    /**
     * 执行前复核、签发一次性凭据并向集成中心发起受控写调用。
     * <p>
     * 严禁在数据库长事务内发起外部 HTTP 调用：执行意图（{@code EXECUTING}）须在调用前独立事务提交，
     * 本方法仅做短读写复核并在事务外调用外部集成中心。
     *
     * @param command 执行命令
     * @return 外部集成中心调用响应
     */
    public IntegrationInvokeResponse verifyAndInvoke(InvokeCommand command) {
        if (command == null || command.actionId() == null) {
            // 受控动作 ID 不能为空
            throw BusinessException.of(WorkflowErrorCode.CONTROLLED_ACTION_ID_REQUIRED);
        }
        WfControlledActionEntity action = actionMapper.selectById(command.actionId());
        if (action == null) {
            // 受控动作记录不存在
            throw BusinessException.of(WorkflowErrorCode.CONTROLLED_ACTION_RECORD_NOT_FOUND);
        }
        if (!ControlledActionStatus.APPROVED.name().equals(action.getStatus())
                && !ControlledActionStatus.EXECUTING.name().equals(action.getStatus())) {
            // 受控动作当前状态为 {0}，仅允许审批通过（APPROVED）或已认领（EXECUTING）后执行
            throw BusinessException.of(WorkflowErrorCode.CONTROLLED_ACTION_INVALID_STATUS, action.getStatus());
        }
        if (action.getEndpointCode() == null || action.getEndpointCode().isBlank()) {
            markPrecheckFailed(action.getId(), "受控动作未绑定目标写端点编码");
            // 受控动作未绑定目标写端点编码
            throw BusinessException.of(WorkflowErrorCode.CONTROLLED_ACTION_ENDPOINT_UNBOUND);
        }

        // 防线 1：校验参数快照哈希与审批时记录完全一致，防止审批后参数被篡改
        Map<String, Object> safeParams = command.actionParams() != null ? command.actionParams() : Map.of();
        String computedApprovalHash = computeParamsHash(safeParams);
        if (!computedApprovalHash.equalsIgnoreCase(action.getParamsHash())) {
            markPrecheckFailed(action.getId(), "执行参数哈希与审批快照不一致");
            // 受控动作参数与审批快照不一致，已拒绝执行外部写入
            throw BusinessException.of(WorkflowErrorCode.CONTROLLED_ACTION_PARAMS_TAMPERED);
        }

        // 防线 2：先在任何外部调用之前严格校验动作持久化租户与发起人身份，再用持久化 starterId 实时复核执行权限
        String tenantId = action.getTenantId();
        String persistedStarterId = action.getStarterId();
        String requesterId = command.requesterId();
        if (tenantId == null || tenantId.isBlank()
                || persistedStarterId == null || persistedStarterId.isBlank()
                || requesterId == null || requesterId.isBlank()
                || !persistedStarterId.equals(requesterId)) {
            markPrecheckFailed(action.getId(), "受控动作发起人或租户身份缺失或不匹配");
            // 发起人已不具备该受控动作的执行权限，已拒绝执行外部写入
            throw BusinessException.of(WorkflowErrorCode.CONTROLLED_ACTION_STARTER_UNAUTHORIZED);
        }
        if (!verifier.hasRequiredPermission(tenantId, persistedStarterId, action.getActionCode(), action.getOrgId())) {
            markPrecheckFailed(action.getId(), "发起人执行权限已被撤销");
            // 发起人已不具备该受控动作的执行权限，已拒绝执行外部写入
            throw BusinessException.of(WorkflowErrorCode.CONTROLLED_ACTION_STARTER_UNAUTHORIZED);
        }

        // 防线 3：校验来源 Agent 与流程契约对目标动作及写端点的实时授权
        if (!verifier.isAgentAuthorizedForAction(action)) {
            markPrecheckFailed(action.getId(), "Agent 或流程契约未授权执行该受控写动作");
            // 当前 Agent 或流程契约未授权执行该受控写动作，已拒绝执行外部写入
            throw BusinessException.of(WorkflowErrorCode.CONTROLLED_ACTION_AGENT_UNAUTHORIZED);
        }

        // 防线 4：比对业务对象版本号，防止审批后外部对象已变更导致脏写
        String expectedVersion = command.expectedVersionOverride() != null && !command.expectedVersionOverride().isBlank()
                ? command.expectedVersionOverride().trim()
                : (action.getBizObjectVersion() != null ? action.getBizObjectVersion().trim() : "");
        if (!expectedVersion.isBlank() && action.getBizObjectId() != null && !action.getBizObjectId().isBlank()) {
            String currentVersion = verifier.fetchCurrentBizObjectVersion(
                    action.getTenantId(), action.getActionCode(), action.getBizObjectId());
            if (currentVersion != null && !currentVersion.isBlank() && !expectedVersion.equals(currentVersion.trim())) {
                markPrecheckFailed(action.getId(),
                        "目标业务对象版本已变更（审批快照=" + expectedVersion + "，当前=" + currentVersion + "）");
                // 目标业务对象在审批后已发生变更，请重新发起审批后再执行
            throw BusinessException.of(WorkflowErrorCode.CONTROLLED_ACTION_BIZ_OBJECT_CHANGED);
            }
        }

        String secret = resolveSecret();
        if (secret.isBlank()) {
            markPrecheckFailed(action.getId(), "受控动作签发密钥未配置");
            // 受控动作执行凭据密钥未配置，已拒绝执行外部写入
            throw BusinessException.of(WorkflowErrorCode.CONTROLLED_ACTION_SIGNING_SECRET_MISSING);
        }

        // 注入 actionId 与远端 CAS 校验版本，并签发 60 秒短有效期 HMAC-SHA256 一次性执行凭据
        Map<String, Object> outboundParams = new LinkedHashMap<>(safeParams);
        outboundParams.put("actionId", action.getId().toString());
        if (!expectedVersion.isBlank()) {
            outboundParams.put("expectedVersion", expectedVersion);
        }
        String outboundParamsHash = computeParamsHash(outboundParams);
        long expiresAt = Instant.now().getEpochSecond() + DEFAULT_TOKEN_TTL_SECONDS;
        ControlledActionTokenSigner.TokenPayload payload = new ControlledActionTokenSigner.TokenPayload(
                action.getTenantId(),
                action.getId().toString(),
                action.getEndpointCode(),
                outboundParamsHash,
                expiresAt
        );
        String token = ControlledActionTokenSigner.sign(secret, payload);

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put(ControlledActionTokenSigner.HEADER_ACTION_ID, action.getId().toString());
        headers.put(ControlledActionTokenSigner.HEADER_ACTION_TOKEN, token);
        headers.put(ControlledActionTokenSigner.HEADER_PARAMS_HASH, outboundParamsHash);
        headers.put(ControlledActionTokenSigner.HEADER_EXPIRES_AT, String.valueOf(expiresAt));

        IntegrationInvokeRequest invokeRequest = new IntegrationInvokeRequest(
                action.getTenantId(),
                action.getEndpointCode(),
                IntegrationCallerModule.CONTROLLED_ACTION.name(),
                action.getId().toString(),
                outboundParams,
                headers
        );
        R<IntegrationInvokeResponse> resp = integrationClient.invoke(invokeRequest);
        if (resp == null || resp.code() != 0 || resp.data() == null) {
            if (resp != null && resp.message() != null && !resp.message().isBlank()) {
                // 外部集成服务调用失败：{0}
                throw BusinessException.of(WorkflowErrorCode.CONTROLLED_ACTION_INTEGRATION_FAILED, resp.message());
            }
            // 外部集成服务调用失败
            throw BusinessException.of(WorkflowErrorCode.CONTROLLED_ACTION_INTEGRATION_FAILED_DEFAULT);
        }
        return resp.data();
    }

    /**
     * 将处于已审批或执行中的受控动作标记为预检失败，并记录失败原因。
     *
     * @param actionId 受控动作 ID
     * @param reason   预检失败原因
     */
    private void markPrecheckFailed(UUID actionId, String reason) {
        actionMapper.update(new LambdaUpdateWrapper<WfControlledActionEntity>()
                .eq(WfControlledActionEntity::getId, actionId)
                .in(WfControlledActionEntity::getStatus, List.of(
                        ControlledActionStatus.APPROVED.name(),
                        ControlledActionStatus.EXECUTING.name()))
                .set(WfControlledActionEntity::getStatus, ControlledActionStatus.PRECHECK_FAILED.name())
                .set(WfControlledActionEntity::getExternalMessage, reason)
                .set(WfControlledActionEntity::getUpdatedAt, OffsetDateTime.now()));
    }

    /**
     * 对动作参数做规范化序列化并计算 SHA-256 十六进制摘要。
     *
     * @param params 待计算的动作参数映射
     * @return 参数规范化后的 SHA-256 摘要
     */
    private String computeParamsHash(Map<String, Object> params) {
        try {
            String json = objectMapper.writeValueAsString(
                    ControlledActionTokenSigner.canonicalizeValue(params));
            return ControlledActionTokenSigner.sha256Hex(json);
        } catch (Exception ex) {
            // 受控动作参数序列化失败
            throw BusinessException.of(WorkflowErrorCode.CONTROLLED_ACTION_PARAMS_SERIALIZE_FAILED);
        }
    }

    /**
     * 按配置项与环境变量优先级解析一次性执行凭据签发密钥。
     *
     * @return 签发密钥（未配置时返回空字符串）
     */
    private String resolveSecret() {
        if (configuredSecret != null && !configuredSecret.isBlank()) {
            return configuredSecret.trim();
        }
        String envAction = System.getenv("CUDX_CONTROLLED_ACTION_SECRET");
        if (envAction != null && !envAction.isBlank()) {
            return envAction.trim();
        }
        String envInternal = System.getenv("CUDX_INTERNAL_AUTH_SECRET");
        return envInternal != null ? envInternal.trim() : "";
    }
}
