package com.cudx.cloud.workflow.controlledaction;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.api.workflow.ai.WorkflowReleaseBundleClient;
import com.cudx.cloud.api.workflow.ai.WorkflowTraceReceiptPatchRequest;
import com.cudx.cloud.api.workflow.ai.WorkflowTraceStartRequest;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfOutboxEventEntity;
import com.cudx.cloud.workflow.enums.WorkflowOutboxEventType;
import com.cudx.cloud.workflow.enums.WorkflowOutboxStatus;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfOutboxEventMapper;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.Map;

/**
 * 受控外部动作审计轨迹（Trace）回执补写与 Outbox 补偿协作者。
 * <p>
 * 负责在受控动作确认生效后直补控制面 Trace 外部回执，并在远程调用失败时自动转入持久化 Outbox 表按指数退避重试。
 */
@Slf4j
final class ControlledActionTraceSyncSupport {

    private final WfOutboxEventMapper outboxMapper;
    private final WfInstanceMapper instanceMapper;
    private final WorkflowReleaseBundleClient releaseBundleClient;
    private final ObjectMapper objectMapper;
    private final ControlledActionExternalResponseSupport responseSupport;
    private final int maxOutboxRetries;

    /**
     * 构造受控外部动作 Trace 同步协作者。
     *
     * @param outboxMapper        Outbox 事件数据访问器
     * @param instanceMapper      流程实例数据访问器
     * @param releaseBundleClient 控制面发布包与 Trace 客户端（可选）
     * @param objectMapper        JSON 序列化与反序列化器
     * @param responseSupport     响应解析与 JSON 安全辅助协作者
     * @param maxOutboxRetries    Outbox 最大重试次数
     */
    ControlledActionTraceSyncSupport(
            WfOutboxEventMapper outboxMapper,
            WfInstanceMapper instanceMapper,
            WorkflowReleaseBundleClient releaseBundleClient,
            ObjectMapper objectMapper,
            ControlledActionExternalResponseSupport responseSupport,
            int maxOutboxRetries
    ) {
        this.outboxMapper = outboxMapper;
        this.instanceMapper = instanceMapper;
        this.releaseBundleClient = releaseBundleClient;
        this.objectMapper = objectMapper;
        this.responseSupport = responseSupport;
        this.maxOutboxRetries = maxOutboxRetries;
    }

    /**
     * 安全补记控制面 Trace 的外部回执号，远程调用失败时自动转入 Outbox 异步补偿重试。
     *
     * @param action    受控动作实体
     * @param receiptId 外部回执号
     */
    void patchTraceReceiptSafe(WfControlledActionEntity action, String receiptId) {
        if (releaseBundleClient == null || action == null || receiptId == null || receiptId.isBlank()) {
            return;
        }
        // P1：先解析并固定原始 traceId，确保远程调用抛异常入队 Outbox 时完整保留原始 traceId 而不被推导值替换
        String resolvedTraceId = resolveTraceIdForAction(action);
        if (resolvedTraceId.isBlank()) {
            return;
        }
        WorkflowTraceReceiptPatchRequest patchReq = new WorkflowTraceReceiptPatchRequest(
                action.getTenantId(),
                resolvedTraceId,
                action.getId(),
                receiptId
        );
        try {
            R<Void> resp = releaseBundleClient.patchTraceReceipt(patchReq);
            if (resp == null || resp.code() != 0) {
                enqueueTraceReceiptOutbox(action, patchReq,
                        resp != null && resp.message() != null ? resp.message() : "远程补写 Trace 回执返回非 0 响应");
            }
        } catch (Exception ex) {
            log.warn("补记受控动作 {} 的 Trace 外部回执失败（traceId={}），已转入 Outbox 异步重试，原因：{}",
                    action.getId(), resolvedTraceId, ex.getMessage());
            enqueueTraceReceiptOutbox(action, patchReq, ex.getMessage());
        }
    }

    /**
     * 处理 Trace 启动登记或回执补写的 Outbox 异步补偿事件。
     *
     * @param event 已加锁的 Outbox 事件记录
     * @return 同步成功返回 {@code true}，失败并已安排重试或置失败返回 {@code false}
     */
    boolean processTraceSyncOutboxEvent(WfOutboxEventEntity event) {
        OffsetDateTime now = OffsetDateTime.now();
        if (releaseBundleClient == null) {
            scheduleTraceOutboxRetry(event, "WorkflowReleaseBundleClient 未装配", now);
            return false;
        }
        try {
            R<Void> resp;
            if (WorkflowOutboxEventType.TRACE_START_SYNC.name().equals(event.getEventType())) {
                WorkflowTraceStartRequest req = objectMapper.readValue(
                        event.getPayloadJson(), WorkflowTraceStartRequest.class);
                resp = releaseBundleClient.registerTraceStart(req);
            } else {
                WorkflowTraceReceiptPatchRequest req = objectMapper.readValue(
                        event.getPayloadJson(), WorkflowTraceReceiptPatchRequest.class);
                resp = releaseBundleClient.patchTraceReceipt(req);
            }
            if (resp != null && resp.code() == 0) {
                outboxMapper.update(new LambdaUpdateWrapper<WfOutboxEventEntity>()
                        .eq(WfOutboxEventEntity::getId, event.getId())
                        .set(WfOutboxEventEntity::getStatus, WorkflowOutboxStatus.DONE.name())
                        .set(WfOutboxEventEntity::getLastError, null)
                        .set(WfOutboxEventEntity::getUpdatedAt, now));
                return true;
            }
            scheduleTraceOutboxRetry(event,
                    resp != null && resp.message() != null ? resp.message() : "远程 Trace 同步返回非 0 响应", now);
            return false;
        } catch (Exception ex) {
            scheduleTraceOutboxRetry(event, ex.getMessage(), now);
            return false;
        }
    }

    /**
     * 将 Outbox 事件标记为 FAILED 并记录最后一次错误信息。
     *
     * @param event    Outbox 事件记录
     * @param errorMsg 错误信息
     */
    void markOutboxFailed(WfOutboxEventEntity event, String errorMsg) {
        outboxMapper.update(new LambdaUpdateWrapper<WfOutboxEventEntity>()
                .eq(WfOutboxEventEntity::getId, event.getId())
                .set(WfOutboxEventEntity::getStatus, WorkflowOutboxStatus.FAILED.name())
                .set(WfOutboxEventEntity::getLastError, errorMsg)
                .set(WfOutboxEventEntity::getUpdatedAt, OffsetDateTime.now()));
    }

    /**
     * 解析受控动作关联的 Trace ID（优先从流程实例冻结依赖读取，缺失时按实例或动作 ID 派生）。
     *
     * @param action 受控动作实体
     * @return 解析得到的 Trace ID
     */
    private String resolveTraceIdForAction(WfControlledActionEntity action) {
        if (action.getInstanceId() != null) {
            try {
                WfInstanceEntity inst = instanceMapper.selectById(action.getInstanceId());
                if (inst != null && inst.getFrozenDependencies() != null && !inst.getFrozenDependencies().isBlank()) {
                    Map<String, Object> frozen = responseSupport.parseJsonMap(inst.getFrozenDependencies());
                    Object rawTrace = frozen.get("traceId");
                    if (rawTrace != null && !String.valueOf(rawTrace).isBlank()) {
                        return String.valueOf(rawTrace).trim();
                    }
                }
            } catch (Exception ex) {
                log.warn("从流程实例 {} 读取 traceId 失败，原因：{}", action.getInstanceId(), ex.getMessage());
            }
            return "wf-" + action.getInstanceId();
        }
        return action.getId() != null ? action.getId().toString() : "";
    }

    /**
     * 将 Trace 回执补写请求写入持久化 Outbox 表等待后续补偿重试。
     *
     * @param action   受控动作实体
     * @param patchReq Trace 回执补写请求
     * @param errorMsg 首次调用失败原因
     */
    private void enqueueTraceReceiptOutbox(
            WfControlledActionEntity action,
            WorkflowTraceReceiptPatchRequest patchReq,
            String errorMsg
    ) {
        OffsetDateTime now = OffsetDateTime.now();
        WfOutboxEventEntity traceOutbox = new WfOutboxEventEntity();
        traceOutbox.setId(UuidV7Util.nextId());
        traceOutbox.setTenantId(action.getTenantId());
        traceOutbox.setActionId(action.getId());
        traceOutbox.setInstanceId(action.getInstanceId());
        traceOutbox.setEventType(WorkflowOutboxEventType.TRACE_RECEIPT_PATCH.name());
        traceOutbox.setDedupKey("trace:receipt:" + action.getId());
        traceOutbox.setPayloadJson(responseSupport.writeJsonSafe(patchReq));
        traceOutbox.setStatus(WorkflowOutboxStatus.PENDING.name());
        traceOutbox.setRetryCount(0);
        traceOutbox.setNextRetryAt(now.plusSeconds(10));
        traceOutbox.setLastError(errorMsg);
        traceOutbox.setCreatedAt(now);
        traceOutbox.setUpdatedAt(now);
        outboxMapper.insertIgnoreConflict(traceOutbox);
    }

    /**
     * 按指数退避策略安排 Trace 同步 Outbox 的下次重试，达到上限后标记为 FAILED。
     *
     * @param event    Outbox 事件记录
     * @param errorMsg 本次失败原因
     * @param now      当前时间
     */
    private void scheduleTraceOutboxRetry(WfOutboxEventEntity event, String errorMsg, OffsetDateTime now) {
        int nextRetry = (event.getRetryCount() != null ? event.getRetryCount() : 0) + 1;
        if (nextRetry >= maxOutboxRetries) {
            markOutboxFailed(event, errorMsg);
            return;
        }
        long backoffSec = Math.min(300L, 10L * (1L << Math.min(nextRetry, 5)));
        outboxMapper.update(new LambdaUpdateWrapper<WfOutboxEventEntity>()
                .eq(WfOutboxEventEntity::getId, event.getId())
                .set(WfOutboxEventEntity::getRetryCount, nextRetry)
                .set(WfOutboxEventEntity::getNextRetryAt, now.plusSeconds(backoffSec))
                .set(WfOutboxEventEntity::getLastError, errorMsg)
                .set(WfOutboxEventEntity::getUpdatedAt, now));
    }
}
