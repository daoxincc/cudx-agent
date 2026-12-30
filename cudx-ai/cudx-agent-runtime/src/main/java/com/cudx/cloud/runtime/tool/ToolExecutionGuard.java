package com.cudx.cloud.runtime.tool;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.runtime.enums.AgentSseEventType;
import com.cudx.cloud.runtime.enums.RuntimeErrorCode;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.util.JsonSupport;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.runtime.config.ToolGovernanceProperties;
import com.cudx.cloud.runtime.entity.ToolExecutionRecordEntity;
import com.cudx.cloud.runtime.enums.ToolExecutionStatus;
import com.cudx.cloud.runtime.execution.AgentRunCoordinator;
import com.cudx.cloud.runtime.mapper.GraphCheckpointMapper;
import com.cudx.cloud.runtime.mapper.ToolExecutionRecordMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Agent 业务工具执行幂等保障与高危写操作 HITL 人工审批守护器。
 * <p>
 * 提供两大核心治理能力：
 * <ol>
 *     <li><b>写工具幂等去重</b>：按 {@code tenantId + runId + endpointCode + canonicalParams} 生成确定性
 *         {@code Idempotency-Key}，写入 {@code agent_runtime.tool_execution_record} 并透传至下游业务系统，
 *         防止模型重试或恢复执行时重复触发外部写操作；</li>
 *     <li><b>高危写操作 HITL 审批挂起与恢复</b>：命中高危方法策略时，持久化检查点至
 *         {@code agent_runtime.graph_checkpoint}，推送 {@code tool_approval_required} 事件并挂起等待人工决策，
 *         支持多副本集群通过 Redis Pub/Sub 跨节点唤醒。</li>
 * </ol>
 */
@Slf4j
@Component
public class ToolExecutionGuard {

    /** Redis 跨节点 HITL 审批唤醒广播通道。 */
    public static final String REDIS_APPROVAL_CHANNEL = "cudx:runtime:tool-approval";

    private final ToolGovernanceProperties properties;
    private final ToolExecutionRecordMapper recordMapper;
    private final GraphCheckpointMapper checkpointMapper;
    private final AgentRunCoordinator runCoordinator;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    /** 本机挂起等待审批的回调 Future（approvalId -> decision）。 */
    private final Map<UUID, CompletableFuture<ApprovalDecision>> pendingFutures = new ConcurrentHashMap<>();

    /** 无 DB 降级时的本地幂等与审批记录存储（用于纯单测与轻量模式）。 */
    private final Map<String, ToolExecutionRecordEntity> localRecordsByKey = new ConcurrentHashMap<>();
    private final Map<UUID, ToolExecutionRecordEntity> localRecordsById = new ConcurrentHashMap<>();

    /**
     * Spring 自动装配构造方法。
     */
    @Autowired
    public ToolExecutionGuard(
            ToolGovernanceProperties properties,
            ObjectProvider<ToolExecutionRecordMapper> recordMapperProvider,
            ObjectProvider<GraphCheckpointMapper> checkpointMapperProvider,
            ObjectProvider<AgentRunCoordinator> coordinatorProvider,
            ObjectProvider<StringRedisTemplate> redisProvider,
            ObjectMapper objectMapper
    ) {
        this.properties = properties != null ? properties : new ToolGovernanceProperties();
        this.recordMapper = recordMapperProvider != null ? recordMapperProvider.getIfAvailable() : null;
        this.checkpointMapper = checkpointMapperProvider != null ? checkpointMapperProvider.getIfAvailable() : null;
        this.runCoordinator = coordinatorProvider != null ? coordinatorProvider.getIfAvailable() : null;
        this.redisTemplate = redisProvider != null ? redisProvider.getIfAvailable() : null;
        this.objectMapper = objectMapper;
    }

    /**
     * 创建指定策略配置的本地内存守护器（供单元测试使用）。
     *
     * @param properties   治理策略配置
     * @param objectMapper JSON 序列化器
     * @return 本地内存守护器
     */
    public static ToolExecutionGuard localWithProperties(
            ToolGovernanceProperties properties,
            ObjectMapper objectMapper
    ) {
        return new ToolExecutionGuard(properties, null, null, null, null, objectMapper);
    }

    /**
     * 创建纯内存默认守护器（供单元测试与兼容构造使用）。
     *
     * @param objectMapper JSON 序列化器
     * @return 本地内存守护器
     */
    public static ToolExecutionGuard localDefault(ObjectMapper objectMapper) {
        return localWithProperties(new ToolGovernanceProperties(), objectMapper);
    }

    /** 工具执行前检查上下文。 */
    public record ToolGuardContext(
            String tenantId,
            String runId,
            String sessionId,
            String userId,
            String endpointCode,
            String endpointName,
            String httpMethod,
            Map<String, Object> params
    ) {}

    /** HITL 人工审批观测元数据。 */
    public record HitlTraceMeta(
            boolean approved,
            String operator,
            String reason,
            long waitMs,
            OffsetDateTime startedAt,
            OffsetDateTime endedAt
    ) {}

    /** 工具执行预检决策结果。 */
    public record GuardCheckResult(
            boolean shouldExecute,
            String idempotencyKey,
            UUID recordId,
            String shortCircuitOutput,
            boolean idempotentHit,
            HitlTraceMeta hitlMeta
    ) {
        /** 兼容四参构造器。 */
        public GuardCheckResult(boolean shouldExecute, String idempotencyKey, UUID recordId, String shortCircuitOutput) {
            this(shouldExecute, idempotencyKey, recordId, shortCircuitOutput, false, null);
        }
    }

    /** 人工审批决策负载。 */
    public record ApprovalDecision(boolean approved, String operator, String reason) {}

    /**
     * 工具执行前置守护：对写操作执行幂等查重占位，并对命中高危策略的操作执行 HITL 挂起审批。
     *
     * @param ctx 工具调用上下文
     * @return 预检结果（{@code shouldExecute=false} 时直接返回 {@code shortCircuitOutput}）
     */
    public GuardCheckResult beforeExecute(ToolGuardContext ctx) {
        // 只读 HTTP 方法直接放行，无需幂等占位与人工审批
        if (!properties.isWriteMethod(ctx.httpMethod())) {
            return new GuardCheckResult(true, null, null, null);
        }
        // 基于租户、runId、接口编码与规范化参数计算确定性幂等键，查询同任务是否已存在执行记录
        String idemKey = computeIdempotencyKey(ctx.tenantId(), ctx.runId(), ctx.endpointCode(), ctx.params());
        ToolExecutionRecordEntity existing = findByIdempotencyKey(ctx.tenantId(), idemKey);
        if (existing != null) {
            ToolExecutionStatus st = ToolExecutionStatus.valueOf(existing.getStatus());
            // 已成功执行：短路复用历史结果，防止 LLM 重试造成外部系统重复写入
            if (st == ToolExecutionStatus.SUCCEEDED) {
                String cached = existing.getResultPayload() != null ? existing.getResultPayload() : "已成功执行";
                return new GuardCheckResult(false, idemKey, existing.getId(),
                        "【幂等命中】该写操作在当前任务中已成功执行，已自动复用上次结果以避免重复写入：\n" + cached,
                        true, null);
            }
            // 处理中或审批中：拦截并发重复提交
            if (st == ToolExecutionStatus.RUNNING || st == ToolExecutionStatus.PENDING_APPROVAL) {
                return new GuardCheckResult(false, idemKey, existing.getId(),
                        "该写操作正在处理或等待确认中，已自动拦截重复提交。",
                        true, null);
            }
            // 已被人工拒绝：同一次运行内不再重复弹窗，直接短路返回拒绝说明
            if (st == ToolExecutionStatus.REJECTED) {
                return new GuardCheckResult(false, idemKey, existing.getId(),
                        "该高危操作已被用户拒绝，未执行外部写操作。",
                        false, null);
            }
        }

        // 写操作占位入库；若命中高危策略则进入 PENDING_APPROVAL 并挂起等待 HITL 人工决策
        boolean needsApproval = properties.requiresApproval(ctx.httpMethod());
        ToolExecutionRecordEntity record = createOrReplaceRecord(ctx, idemKey,
                needsApproval ? ToolExecutionStatus.PENDING_APPROVAL : ToolExecutionStatus.RUNNING);

        HitlTraceMeta hitlMeta = null;
        if (needsApproval) {
            OffsetDateTime approvalStart = OffsetDateTime.now();
            ApprovalDecision decision = awaitHumanApproval(ctx, record);
            OffsetDateTime approvalEnd = OffsetDateTime.now();
            long waitMs = Math.max(0L, approvalEnd.toInstant().toEpochMilli() - approvalStart.toInstant().toEpochMilli());
            hitlMeta = new HitlTraceMeta(
                    decision.approved(), decision.operator(), decision.reason(),
                    waitMs, approvalStart, approvalEnd);
            if (!decision.approved()) {
                String reason = (decision.reason() != null && !decision.reason().isBlank())
                        ? decision.reason() : "用户未批准或确认超时";
                return new GuardCheckResult(false, idemKey, record.getId(),
                        "高危操作「" + ctx.endpointName() + "」未获人工批准，已取消执行（原因：" + reason + "）。",
                        false, hitlMeta);
            }
            // 审批通过后流转为 RUNNING，允许后续真正发起外部接口调用
            markStatus(record.getId(), StatusUpdate.of(ToolExecutionStatus.RUNNING));
        }
        return new GuardCheckResult(true, idemKey, record.getId(), null, false, hitlMeta);
    }

    /**
     * 工具调用结束后回写幂等执行结果。
     *
     * @param recordId      幂等记录 ID（读操作为 {@code null}）
     * @param success       是否执行成功
     * @param resultPayload 执行结果文本
     */
    public void afterExecute(UUID recordId, boolean success, String resultPayload) {
        if (recordId == null) {
            return;
        }
        ToolExecutionStatus finalStatus = success ? ToolExecutionStatus.SUCCEEDED : ToolExecutionStatus.FAILED;
        markStatus(recordId, new StatusUpdate(finalStatus, resultPayload, null, null));
    }

    /**
     * 查询当前登录用户所有待确认的高危工具调用记录。
     *
     * @param user 当前用户上下文
     * @return 待审批记录列表
     */
    public List<ToolExecutionRecordEntity> listPendingApprovals(UserContext user) {
        if (user == null || !user.isAuthenticated()) {
            // 未登录或会话上下文缺失
            throw BusinessException.of(RuntimeErrorCode.SESSION_CONTEXT_MISSING);
        }
        if (recordMapper != null) {
            LambdaQueryWrapper<ToolExecutionRecordEntity> qw = new LambdaQueryWrapper<ToolExecutionRecordEntity>()
                    .eq(ToolExecutionRecordEntity::getTenantId, user.tenantId())
                    .eq(ToolExecutionRecordEntity::getStatus, ToolExecutionStatus.PENDING_APPROVAL.name())
                    .orderByDesc(ToolExecutionRecordEntity::getCreatedAt);
            if (!user.admin()) {
                qw.eq(ToolExecutionRecordEntity::getUserId, user.userId());
            }
            return recordMapper.selectList(qw);
        }
        return localRecordsById.values().stream()
                .filter(r -> Objects.equals(user.tenantId(), r.getTenantId()))
                .filter(r -> ToolExecutionStatus.PENDING_APPROVAL.name().equals(r.getStatus()))
                .filter(r -> user.admin() || Objects.equals(user.userId(), r.getUserId()))
                .toList();
    }

    /**
     * 提交高危工具调用的人工审批决策（强校验租户与归属权，支持集群跨节点唤醒挂起线程）。
     *
     * @param approvalId 审批记录 ID
     * @param approved   是否批准执行
     * @param reason     审批意见或拒绝原因
     * @param operator   审批操作用户上下文
     */
    public void submitDecision(UUID approvalId, boolean approved, String reason, UserContext operator) {
        if (operator == null || !operator.isAuthenticated()) {
            // 未登录或会话上下文缺失
            throw BusinessException.of(RuntimeErrorCode.SESSION_CONTEXT_MISSING);
        }
        ToolExecutionRecordEntity record = findById(approvalId);
        if (record == null) {
            // 待审批工具调用记录不存在
            throw BusinessException.of(RuntimeErrorCode.TOOL_APPROVAL_NOT_FOUND);
        }
        boolean sameTenant = Objects.equals(operator.tenantId(), record.getTenantId());
        boolean sameUser = sameTenant && Objects.equals(operator.userId(), record.getUserId());
        if (!sameUser && !(sameTenant && operator.admin())) {
            // 无权审批其他用户的工具调用请求
            throw BusinessException.of(RuntimeErrorCode.TOOL_APPROVAL_FORBIDDEN);
        }
        if (!ToolExecutionStatus.PENDING_APPROVAL.name().equals(record.getStatus())) {
            // 该工具调用已处理，无法重复审批
            throw BusinessException.of(RuntimeErrorCode.TOOL_APPROVAL_ALREADY_HANDLED);
        }

        String opName = operator.username() != null && !operator.username().isBlank()
                ? operator.username() : operator.userId();
        ToolExecutionStatus nextStatus = approved ? ToolExecutionStatus.APPROVED : ToolExecutionStatus.REJECTED;
        markStatus(approvalId, new StatusUpdate(nextStatus, null, opName, reason));

        // 优先唤醒本机挂起等待的审批 Future；若审批请求路由到其他实例，则通过 Redis Pub/Sub 跨节点广播唤醒
        ApprovalDecision decision = new ApprovalDecision(approved, opName, reason != null ? reason : "");
        CompletableFuture<ApprovalDecision> localFuture = pendingFutures.remove(approvalId);
        if (localFuture != null) {
            localFuture.complete(decision);
        } else if (redisTemplate != null) {
            try {
                Map<String, Object> msg = new LinkedHashMap<>();
                msg.put("approvalId", approvalId.toString());
                msg.put("approved", approved);
                msg.put("operator", opName);
                msg.put("reason", decision.reason());
                redisTemplate.convertAndSend(REDIS_APPROVAL_CHANNEL, objectMapper.writeValueAsString(msg));
            } catch (Exception ex) {
                log.warn("广播跨节点 HITL 审批决策失败: approvalId={}, reason={}",
                        approvalId, ex.getMessage());
            }
        }
    }

    /**
     * 处理来自 Redis Pub/Sub 的跨节点 HITL 审批唤醒消息。
     *
     * @param payloadJson 广播消息 JSON
     */
    public void handleRemoteApprovalSignal(String payloadJson) {
        if (payloadJson == null || payloadJson.isBlank()) {
            return;
        }
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> msg = objectMapper.readValue(payloadJson, Map.class);
            UUID approvalId = UUID.fromString(String.valueOf(msg.get("approvalId")));
            boolean approved = Boolean.TRUE.equals(msg.get("approved"));
            String operator = msg.get("operator") != null ? String.valueOf(msg.get("operator")) : "";
            String reason = msg.get("reason") != null ? String.valueOf(msg.get("reason")) : "";
            CompletableFuture<ApprovalDecision> future = pendingFutures.remove(approvalId);
            if (future != null) {
                future.complete(new ApprovalDecision(approved, operator, reason));
            }
        } catch (Exception ex) {
            log.warn("处理远端 HITL 审批唤醒信号失败: {}", ex.getMessage());
        }
    }

    /**
     * 生成确定性的写操作幂等键（同一次运行内相同工具与相同归一化参数生成相同 Key）。
     *
     * @param tenantId     租户标识
     * @param runId        运行 ID
     * @param endpointCode 接口编码
     * @param params       调用参数
     * @return 幂等键字符串
     */
    public String computeIdempotencyKey(String tenantId, String runId, String endpointCode, Map<String, Object> params) {
        try {
            Map<String, Object> sorted = params != null ? new TreeMap<>(params) : Map.of();
            String canonicalParams = objectMapper.writeValueAsString(sorted);
            String raw = tenantId + ":" + runId + ":" + endpointCode + ":" + canonicalParams;
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            return "idem_" + HexFormat.of().formatHex(hash).substring(0, 48);
        } catch (Exception ex) {
            return "idem_" + UuidV7Util.nextIdString();
        }
    }

    /**
     * 挂起当前工具执行线程并推送 HITL 审批事件至前端，等待人工决策、超时自动拒绝或任务中断。
     *
     * @param ctx    工具调用上下文
     * @param record 已持久化的待审批工具执行记录
     * @return 最终人工审批决策结果
     */
    private ApprovalDecision awaitHumanApproval(ToolGuardContext ctx, ToolExecutionRecordEntity record) {
        // 先写入中断检查点，确保审批挂起态可观测、可审计
        persistCheckpointSafely(ctx, record);
        CompletableFuture<ApprovalDecision> future = new CompletableFuture<>();
        pendingFutures.put(record.getId(), future);

        if (runCoordinator != null) {
            runCoordinator.publishEvent(ctx.runId(), AgentSseEventType.TOOL_APPROVAL_REQUIRED.eventName(), Map.of(
                    "approvalId", record.getId().toString(),
                    "runId", ctx.runId(),
                    "endpointCode", ctx.endpointCode(),
                    "endpointName", ctx.endpointName(),
                    "httpMethod", ctx.httpMethod(),
                    "params", ctx.params() != null ? ctx.params() : Map.of(),
                    "timeoutSeconds", properties.getApprovalTimeoutSeconds()
            ));
        }

        // 限时阻塞等待人工审批，超时或线程中断均按安全封闭原则自动拒绝
        try {
            long waitSec = Math.max(10L, properties.getApprovalTimeoutSeconds());
            return future.get(waitSec, TimeUnit.SECONDS);
        } catch (TimeoutException ex) {
            pendingFutures.remove(record.getId());
            markStatus(record.getId(), new StatusUpdate(ToolExecutionStatus.REJECTED, null, "system", "人工审批超时自动拒绝"));
            return new ApprovalDecision(false, "system", "人工审批超时（" + properties.getApprovalTimeoutSeconds() + " 秒）");
        } catch (InterruptedException ex) {
            pendingFutures.remove(record.getId());
            Thread.currentThread().interrupt();
            markStatus(record.getId(), new StatusUpdate(ToolExecutionStatus.REJECTED, null, "system", "任务已取消"));
            return new ApprovalDecision(false, "system", "任务已中止");
        } catch (Exception ex) {
            pendingFutures.remove(record.getId());
            markStatus(record.getId(), new StatusUpdate(ToolExecutionStatus.REJECTED, null, "system", "审批等待异常"));
            return new ApprovalDecision(false, "system", "审批等待异常");
        }
    }

    /**
     * 安全持久化 HITL 审批挂起前的图检查点快照，异常时仅告警不阻断审批流程。
     *
     * @param ctx    工具调用上下文
     * @param record 待审批工具执行记录
     */
    private void persistCheckpointSafely(ToolGuardContext ctx, ToolExecutionRecordEntity record) {
        if (checkpointMapper == null) {
            return;
        }
        try {
            String threadId = (ctx.sessionId() != null && !ctx.sessionId().isBlank()) ? ctx.sessionId() : ctx.runId();
            Map<String, Object> state = new LinkedHashMap<>();
            state.put("runId", ctx.runId());
            state.put("approvalId", record.getId().toString());
            state.put("endpointCode", ctx.endpointCode());
            state.put("httpMethod", ctx.httpMethod());
            state.put("params", ctx.params() != null ? ctx.params() : Map.of());
            Map<String, Object> meta = Map.of(
                    "tenantId", ctx.tenantId(),
                    "userId", ctx.userId(),
                    "status", ToolExecutionStatus.PENDING_APPROVAL.name()
            );
            checkpointMapper.upsertCheckpoint(
                    threadId,
                    record.getId().toString(),
                    ctx.endpointCode(),
                    objectMapper.writeValueAsString(state),
                    objectMapper.writeValueAsString(meta)
            );
        } catch (Exception ex) {
            log.warn("持久化 HITL 检查点 graph_checkpoint 失败: approvalId={}, reason={}",
                    record.getId(), ex.getMessage());
        }
    }

    /**
     * 创建新的工具执行幂等占位记录；若并发重试时命中唯一键冲突且存在旧记录，则复用并更新其状态。
     *
     * @param ctx           工具调用上下文
     * @param idemKey       确定性幂等键
     * @param initialStatus 初始执行状态
     * @return 已落库或复用的工具执行记录实体
     */
    private ToolExecutionRecordEntity createOrReplaceRecord(
            ToolGuardContext ctx,
            String idemKey,
            ToolExecutionStatus initialStatus
    ) {
        OffsetDateTime now = OffsetDateTime.now();
        ToolExecutionRecordEntity entity = new ToolExecutionRecordEntity();
        entity.setId(UuidV7Util.nextId());
        entity.setTenantId(ctx.tenantId());
        entity.setIdempotencyKey(idemKey);
        entity.setRunId(ctx.runId());
        entity.setSessionId(tryParseUuid(ctx.sessionId()));
        entity.setUserId(ctx.userId() != null ? ctx.userId() : "");
        entity.setEndpointCode(ctx.endpointCode());
        entity.setHttpMethod(ctx.httpMethod() != null ? ctx.httpMethod() : "POST");
        entity.setParamsJson(writeJsonSafe(ctx.params()));
        entity.setStatus(initialStatus.name());

        if (recordMapper != null) {
            try {
                recordMapper.insert(entity);
            } catch (Exception ex) {
                // 并发重试场景若已存在 FAILED 旧记录则局部更新复用
                ToolExecutionRecordEntity existing = findByIdempotencyKey(ctx.tenantId(), idemKey);
                if (existing != null) {
                    markStatus(existing.getId(), StatusUpdate.of(initialStatus));
                    existing.setStatus(initialStatus.name());
                    return existing;
                }
                log.warn("写入 tool_execution_record 幂等记录失败: idemKey={}, reason={}", idemKey, ex.getMessage());
            }
        } else {
            entity.setCreatedAt(now);
            entity.setUpdatedAt(now);
            localRecordsByKey.put(ctx.tenantId() + ":" + idemKey, entity);
            localRecordsById.put(entity.getId(), entity);
        }
        return entity;
    }

    /** 工具状态局部更新参数对象。 */
    private record StatusUpdate(
            ToolExecutionStatus status,
            String resultPayload,
            String approvedBy,
            String rejectReason
    ) {
        static StatusUpdate of(ToolExecutionStatus status) {
            return new StatusUpdate(status, null, null, null);
        }
    }

    /**
     * 定向局部更新工具执行记录的状态、执行结果与审批信息，同步刷新本地内存副本。
     *
     * @param id     工具执行记录 ID
     * @param update 状态更新载荷
     */
    private void markStatus(UUID id, StatusUpdate update) {
        OffsetDateTime now = OffsetDateTime.now();
        if (recordMapper != null) {
            try {
                LambdaUpdateWrapper<ToolExecutionRecordEntity> uw = new LambdaUpdateWrapper<ToolExecutionRecordEntity>()
                        .eq(ToolExecutionRecordEntity::getId, id)
                        .set(ToolExecutionRecordEntity::getStatus, update.status().name())
                        .set(ToolExecutionRecordEntity::getUpdatedAt, now);
                if (update.resultPayload() != null) {
                    uw.set(ToolExecutionRecordEntity::getResultPayload, update.resultPayload());
                }
                if (update.approvedBy() != null) {
                    uw.set(ToolExecutionRecordEntity::getApprovedBy, update.approvedBy())
                            .set(ToolExecutionRecordEntity::getApprovedAt, now);
                }
                if (update.rejectReason() != null) {
                    uw.set(ToolExecutionRecordEntity::getRejectReason, update.rejectReason());
                }
                recordMapper.update(uw);
            } catch (Exception ex) {
                log.warn("更新 tool_execution_record 状态失败: id={}, status={}, reason={}",
                        id, update.status(), ex.getMessage());
            }
        }
        ToolExecutionRecordEntity local = localRecordsById.get(id);
        if (local != null) {
            local.setStatus(update.status().name());
            local.setUpdatedAt(now);
            if (update.resultPayload() != null) {
                local.setResultPayload(update.resultPayload());
            }
            if (update.approvedBy() != null) {
                local.setApprovedBy(update.approvedBy());
                local.setApprovedAt(now);
            }
            if (update.rejectReason() != null) {
                local.setRejectReason(update.rejectReason());
            }
        }
    }

    /**
     * 按租户与幂等键查询已存在的工具执行记录（支持数据库与本地内存降级双模式）。
     *
     * @param tenantId 租户 ID
     * @param idemKey  幂等键
     * @return 命中的执行记录，不存在时返回 {@code null}
     */
    private ToolExecutionRecordEntity findByIdempotencyKey(String tenantId, String idemKey) {
        if (recordMapper != null) {
            return recordMapper.selectOne(new LambdaQueryWrapper<ToolExecutionRecordEntity>()
                    .eq(ToolExecutionRecordEntity::getTenantId, tenantId)
                    .eq(ToolExecutionRecordEntity::getIdempotencyKey, idemKey));
        }
        return localRecordsByKey.get(tenantId + ":" + idemKey);
    }

    /**
     * 按主键 ID 查询工具执行记录（支持数据库与本地内存降级双模式）。
     *
     * @param id 工具执行记录 ID
     * @return 执行记录实体，不存在时返回 {@code null}
     */
    private ToolExecutionRecordEntity findById(UUID id) {
        if (recordMapper != null) {
            return recordMapper.selectById(id);
        }
        return localRecordsById.get(id);
    }

    /**
     * 尝试解析 UUID 字符串，格式非法或为空时返回 {@code null}。
     *
     * @param raw 原始字符串
     * @return 解析后的 {@link UUID}，无效时返回 {@code null}
     */
    private UUID tryParseUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /**
     * 安全将对象序列化为 JSON 字符串，空对象默认序列化为空 JSON 对象。
     *
     * @param obj 待序列化对象
     * @return JSON 字符串
     */
    private String writeJsonSafe(Object obj) {
        return JsonSupport.toJson(objectMapper, obj != null ? obj : Map.of());
    }
}
