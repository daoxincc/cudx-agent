package com.cudx.cloud.workflow.listener;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cudx.cloud.api.workflow.enums.WorkflowListenerEventType;
import com.cudx.cloud.api.workflow.enums.WorkflowListenerExecMode;
import com.cudx.cloud.api.workflow.listener.WorkflowListenerEvent;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfListenerLogEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.enums.WorkflowListenerLogStatus;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfListenerLogMapper;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 工作流业务监听器幂等、排他锁与执行作用域匹配协作者。
 * <p>
 * 负责事件级事务排他咨询锁有序获取、派发期与重试期的同执行作用域/同配置槽位
 * {@code IN_PROGRESS} 阻断探测以及跨三段/两段/无指纹旧格式的成功日志安全复用。
 */
final class WorkflowListenerIdempotencySupport {

    private final WorkflowListenerEventSupport eventSupport;
    private final WorkflowListenerReplaySnapshotSupport replaySupport;
    private final WfListenerLogMapper logMapper;
    private final WfInstanceMapper instanceMapper;
    private final ObjectMapper objectMapper;

    /**
     * 构造幂等与作用域匹配协作者所需的持久层依赖封装。
     *
     * @param logMapper      监听日志 Mapper
     * @param instanceMapper 流程实例 Mapper
     * @param objectMapper   Jackson 对象映射器
     */
    record IdempotencyDeps(
            WfListenerLogMapper logMapper,
            WfInstanceMapper instanceMapper,
            ObjectMapper objectMapper
    ) {}

    /**
     * 自动续跑查询可复用成功日志的参数封装（兼容三段新指纹、上一版两段指纹与最早无指纹格式）。
     *
     * @param tenantId                 租户 ID
     * @param eventId                  含表单+变量+意见三段输入指纹的新格式事件 ID
     * @param legacyFormCommentEventId 含表单+意见两段输入指纹的上一版事件 ID
     * @param legacyEventId            不含输入指纹的最早旧格式事件 ID
     * @param inputDigest              本次触发的规范化三段输入指纹
     * @param eventType                监听事件类型
     */
    record LegacyLogLookup(
            String tenantId,
            String eventId,
            String legacyFormCommentEventId,
            String legacyEventId,
            String inputDigest,
            WorkflowListenerEventType eventType
    ) {}

    /**
     * 自动续跑检查同执行作用域未确认 {@code IN_PROGRESS} 日志的参数封装。
     *
     * @param tenantId          租户 ID
     * @param candidateEventIds 候选新/旧格式事件 ID 列表
     * @param ctx               当前监听器触发上下文
     * @param spec              当前监听器规格配置
     * @param specIndex         当前监听器在节点配置中的下标
     */
    record DispatchInProgressProbe(
            String tenantId,
            List<String> candidateEventIds,
            WorkflowListenerDispatcher.ListenerTriggerContext ctx,
            WorkflowListenerEventSupport.ListenerSpec spec,
            int specIndex
    ) {}

    /**
     * 同作用域与同配置槽位比对上下文（缓存一次快照与反序列化解析结果，避免循环重复查库）。
     *
     * @param tenantId       租户 ID
     * @param oldLog         待重试日志
     * @param oldTaskId      待重试日志的审批任务 ID
     * @param oldEvent       待重试日志解析出的完整事件（截断损坏时为 null）
     * @param oldSpecIndex   待重试日志归属的监听器配置下标（未定位为 -1）
     * @param instance       流程实例实体（可为 null）
     * @param allSpecs       节点该事件类型的全部启用监听器配置
     * @param nodeExecutions 节点执行记录列表
     */
    private record ScopeMatchContext(
            String tenantId,
            WfListenerLogEntity oldLog,
            String oldTaskId,
            WorkflowListenerEvent oldEvent,
            int oldSpecIndex,
            WfInstanceEntity instance,
            List<WorkflowListenerEventSupport.ListenerSpec> allSpecs,
            List<WfNodeExecutionEntity> nodeExecutions
    ) {}

    /**
     * 反向解析监听器配置下标所需的只读快照数据封装。
     *
     * @param instance       流程实例实体
     * @param allSpecs       节点全部启用监听器规格
     * @param nodeExecutions 节点执行记录列表
     */
    private record ReplayScopeData(
            WfInstanceEntity instance,
            List<WorkflowListenerEventSupport.ListenerSpec> allSpecs,
            List<WfNodeExecutionEntity> nodeExecutions
    ) {}

    /**
     * 构造幂等与作用域匹配协作者。
     *
     * @param eventSupport  事件与指纹协作者
     * @param replaySupport 历史快照重放协作者
     * @param deps          持久层与序列化依赖集合
     */
    WorkflowListenerIdempotencySupport(
            WorkflowListenerEventSupport eventSupport,
            WorkflowListenerReplaySnapshotSupport replaySupport,
            IdempotencyDeps deps
    ) {
        this.eventSupport = eventSupport;
        this.replaySupport = replaySupport;
        this.logMapper = deps.logMapper();
        this.instanceMapper = deps.instanceMapper();
        this.objectMapper = deps.objectMapper();
    }

    /**
     * 按固定字典序对多个事件 ID 去重后依次加事务级排他咨询锁，防止并发重试间产生死锁。
     *
     * @param tenantId 租户 ID
     * @param eventIds 待加锁的事件 ID 列表
     */
    void lockAllEventsInOrder(String tenantId, List<String> eventIds) {
        if (eventIds == null || eventIds.isEmpty()) {
            return;
        }
        List<String> sorted = eventIds.stream()
                .filter(id -> id != null && !id.isBlank())
                .distinct()
                .sorted()
                .toList();
        for (String id : sorted) {
            lockEventIfAvailable(tenantId, id);
        }
    }

    /**
     * 对指定 {@code (tenantId, eventId)} 加事务级排他咨询锁。
     *
     * @param tenantId 租户 ID
     * @param eventId  事件 ID
     */
    private void lockEventIfAvailable(String tenantId, String eventId) {
        if (logMapper != null && eventId != null && !eventId.isBlank()) {
            logMapper.lockEventExclusive(tenantId, eventId);
        }
    }

    /**
     * 查询可安全复用的成功监听日志：优先匹配当前三段指纹 {@code eventId}，未命中时依次兼容查询
     * 上一版两段指纹 {@code legacyFormCommentEventId} 与最早无指纹 {@code legacyEventId}，
     * 并严格校验完整三段输入指纹一致性，防止旧版截断丢失变量或输入变化后误复用过期校验。
     *
     * @param lookup 查询上下文参数
     * @return 可复用（或需按 fail-closed 阻断）的成功日志，未命中或输入已变更时返回 null
     */
    WfListenerLogEntity findReusableSucceededLog(LegacyLogLookup lookup) {
        WfListenerLogEntity exact = replaySupport.findSucceededListenerLog(lookup.tenantId(), lookup.eventId());
        if (exact != null) {
            return exact;
        }
        WfListenerLogEntity legacyTwoPart = checkLegacySucceededLog(lookup, lookup.legacyFormCommentEventId());
        if (legacyTwoPart != null) {
            return legacyTwoPart;
        }
        return checkLegacySucceededLog(lookup, lookup.legacyEventId());
    }

    /**
     * 查询候选事件 ID 及同执行作用域同监听器槽位下是否存在未落盘结果的 {@code IN_PROGRESS} 预写日志，
     * 防止另一分支更新变量或修改表单导致生成新 {@code eventId} 时绕过未确认旧调用的 fail-closed 阻断。
     *
     * @param probe 自动续跑未确认日志查询参数
     * @return 命中的预写态日志，不存在时返回 null
     */
    WfListenerLogEntity findInProgressListenerLog(DispatchInProgressProbe probe) {
        if (logMapper == null || probe == null) {
            return null;
        }
        List<String> ids = probe.candidateEventIds() != null
                ? probe.candidateEventIds().stream()
                .filter(id -> id != null && !id.isBlank())
                .distinct()
                .toList()
                : List.of();
        if (!ids.isEmpty()) {
            List<WfListenerLogEntity> byIds = logMapper.selectList(
                    new LambdaQueryWrapper<WfListenerLogEntity>()
                            .eq(WfListenerLogEntity::getTenantId, probe.tenantId())
                            .in(WfListenerLogEntity::getEventId, ids)
                            .eq(WfListenerLogEntity::getStatus, WorkflowListenerLogStatus.IN_PROGRESS.name())
            );
            if (byIds != null && !byIds.isEmpty()) {
                return byIds.getFirst();
            }
        }
        WorkflowListenerDispatcher.ListenerTriggerContext ctx = probe.ctx();
        WorkflowListenerEventSupport.ListenerSpec spec = probe.spec();
        if (ctx == null || ctx.instance() == null || ctx.instance().getId() == null
                || ctx.node() == null || ctx.eventType() == null || spec == null) {
            return null;
        }
        List<WfListenerLogEntity> sameTarget = logMapper.selectList(
                new LambdaQueryWrapper<WfListenerLogEntity>()
                        .eq(WfListenerLogEntity::getTenantId, probe.tenantId())
                        .eq(WfListenerLogEntity::getInstanceId, ctx.instance().getId())
                        .eq(WfListenerLogEntity::getNodeId, ctx.node().id())
                        .eq(WfListenerLogEntity::getEventType, ctx.eventType().name())
                        .eq(WfListenerLogEntity::getTargetType, spec.targetType().name())
                        .eq(WfListenerLogEntity::getTargetService, eventSupport.asString(spec.targetService()))
                        .eq(WfListenerLogEntity::getHandlerCode, eventSupport.asString(spec.handlerCode()))
                        .eq(WfListenerLogEntity::getEndpointCode, eventSupport.asString(spec.endpointCode()))
                        .eq(WfListenerLogEntity::getStatus, WorkflowListenerLogStatus.IN_PROGRESS.name())
        );
        if (sameTarget == null || sameTarget.isEmpty()) {
            return null;
        }
        String currentTaskId = ctx.taskId() != null ? ctx.taskId().toString() : "";
        String currentExecKey = ctx.executionKey() != null ? ctx.executionKey().trim() : "";
        Map<String, Object> expectedExtra = spec.extraParams() != null ? spec.extraParams() : Map.of();
        for (WfListenerLogEntity candidate : sameTarget) {
            if (!isSameExecutionScopeForDispatch(candidate, ctx.eventType(), currentTaskId, currentExecKey)) {
                continue;
            }
            if (isSameListenerSlotForDispatch(candidate, probe, expectedExtra)) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * 计算与手工重试目标日志关联的全部新/旧事件 ID（用于跨格式加锁与已成功/未确认校验）。
     *
     * @param tenantId 租户 ID
     * @param oldLog   待重试的旧日志
     * @return 关联事件 ID 列表
     */
    List<String> resolveRelatedEventIdsForRetry(String tenantId, WfListenerLogEntity oldLog) {
        Set<String> ids = new LinkedHashSet<>();
        if (oldLog.getEventId() != null && !oldLog.getEventId().isBlank()) {
            ids.add(oldLog.getEventId());
        }
        if (instanceMapper == null || oldLog.getInstanceId() == null) {
            return new ArrayList<>(ids);
        }
        WfInstanceEntity inst = instanceMapper.selectOne(
                new LambdaQueryWrapper<WfInstanceEntity>()
                        .eq(WfInstanceEntity::getTenantId, tenantId)
                        .eq(WfInstanceEntity::getId, oldLog.getInstanceId())
        );
        if (inst == null) {
            return new ArrayList<>(ids);
        }
        WorkflowGraph.WorkflowNode node = replaySupport.loadNodeFromVersionSnapshot(tenantId, inst, oldLog.getNodeId());
        WorkflowListenerEventType eventType = WorkflowListenerEventType.parseOrNull(oldLog.getEventType());
        if (node == null || eventType == null) {
            return new ArrayList<>(ids);
        }
        List<WorkflowListenerEventSupport.ListenerSpec> allSpecs = eventSupport.extractListeners(node, eventType);
        List<WfNodeExecutionEntity> nodeExecutions = replaySupport.loadNodeExecutions(
                tenantId, inst.getId(), oldLog.getNodeId());
        Map<String, String> prefixFields = eventSupport.extractScalarPrefixFields(oldLog.getRequestPayload());
        WorkflowListenerReplaySnapshotSupport.SpecMatchResult match = replaySupport.matchListenerSpecForReplay(
                new WorkflowListenerReplaySnapshotSupport.ReplayMatchInput(tenantId, inst, oldLog, allSpecs),
                nodeExecutions,
                prefixFields);
        if (match.spec() != null && match.specIndex() >= 0
                && match.executionKey() != null && !match.executionKey().isBlank()) {
            String legacyId = eventSupport.computeDeterministicEventId(
                    new WorkflowListenerEventSupport.DeterministicEventScope(
                            tenantId, inst.getId(), oldLog.getNodeId(), match.executionKey(), ""),
                    eventType, match.spec(), match.specIndex());
            ids.add(legacyId);
            String comment = prefixFields.getOrDefault("comment", "");
            Map<String, Object> formMap = eventSupport.readJsonMap(inst.getFormData());
            Map<String, Object> varsMap = eventSupport.readJsonMap(inst.getVariables());
            String legacyFormCommentDigest = eventSupport.computeLegacyFormCommentDigest(formMap, comment);
            String legacyFormCommentId = eventSupport.computeDeterministicEventId(
                    new WorkflowListenerEventSupport.DeterministicEventScope(
                            tenantId, inst.getId(), oldLog.getNodeId(), match.executionKey(), legacyFormCommentDigest),
                    eventType, match.spec(), match.specIndex());
            ids.add(legacyFormCommentId);
            String currentDigest = eventSupport.computeInputDigest(formMap, varsMap, comment);
            String currentId = eventSupport.computeDeterministicEventId(
                    new WorkflowListenerEventSupport.DeterministicEventScope(
                            tenantId, inst.getId(), oldLog.getNodeId(), match.executionKey(), currentDigest),
                    eventType, match.spec(), match.specIndex());
            ids.add(currentId);
        }
        return new ArrayList<>(ids);
    }

    /**
     * 检查候选事件 ID 集合中是否已有任意一条响应载荷完好的 {@code SUCCESS} 日志。
     *
     * @param tenantId 租户 ID
     * @param eventIds 候选事件 ID 列表
     * @return 存在完好成功日志返回 true
     */
    boolean hasAnyUsableSucceededLog(String tenantId, List<String> eventIds) {
        for (String eid : eventIds) {
            if (replaySupport.findUsableSucceededListenerLog(tenantId, eid) != null) {
                return true;
            }
        }
        return false;
    }

    /**
     * 手工重试前检查关联事件 ID 及同执行作用域同监听器槽位下是否存在未确认的 {@code IN_PROGRESS} 日志。
     *
     * @param tenantId     租户 ID
     * @param oldLog       待重试的旧日志
     * @param lockEventIds 已加锁的关联事件 ID 列表
     * @return 命中的未确认日志，不存在返回 null
     */
    WfListenerLogEntity findInProgressLogForRetry(
            String tenantId,
            WfListenerLogEntity oldLog,
            List<String> lockEventIds
    ) {
        if (logMapper == null || oldLog == null) {
            return null;
        }
        if (lockEventIds != null && !lockEventIds.isEmpty()) {
            List<WfListenerLogEntity> byIds = logMapper.selectList(
                    new LambdaQueryWrapper<WfListenerLogEntity>()
                            .eq(WfListenerLogEntity::getTenantId, tenantId)
                            .in(WfListenerLogEntity::getEventId, lockEventIds)
                            .eq(WfListenerLogEntity::getStatus, WorkflowListenerLogStatus.IN_PROGRESS.name())
            );
            if (byIds != null && !byIds.isEmpty()) {
                return byIds.getFirst();
            }
        }
        if (oldLog.getInstanceId() == null
                || WorkflowListenerExecMode.ASYNC.name().equalsIgnoreCase(oldLog.getExecMode())) {
            return null;
        }
        List<WfListenerLogEntity> sameTargetInProgress = querySameTargetLogsByStatus(
                tenantId, oldLog, WorkflowListenerLogStatus.IN_PROGRESS);
        if (sameTargetInProgress.isEmpty()) {
            return null;
        }
        ScopeMatchContext scopeCtx = buildScopeMatchContext(tenantId, oldLog);
        for (WfListenerLogEntity candidate : sameTargetInProgress) {
            if (isSameExecutionScopeForRetry(oldLog, candidate, scopeCtx.oldTaskId())
                    && isSameListenerSlotForRetry(scopeCtx, candidate, true)) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * 针对 {@code FAILED} 同步日志，检查同一流程实例、同一节点、同一事件类型、同一目标监听器及同一监听器配置槽位
     * 在相同执行作用域下是否已通过自动续跑以新 {@code eventId} 成功执行过，防止流程已推进后手工重试旧失败日志引发重复调用。
     *
     * @param tenantId 租户 ID
     * @param oldLog   待重试的旧日志
     * @return 同一作用域同槽位已存在完好成功日志返回 true
     */
    boolean hasSucceededLogInSameExecutionScope(String tenantId, WfListenerLogEntity oldLog) {
        if (logMapper == null || oldLog == null || oldLog.getInstanceId() == null
                || !WorkflowListenerLogStatus.FAILED.name().equalsIgnoreCase(oldLog.getStatus())
                || WorkflowListenerExecMode.ASYNC.name().equalsIgnoreCase(oldLog.getExecMode())) {
            return false;
        }
        List<WfListenerLogEntity> sameTargetSucceeded = querySameTargetLogsByStatus(
                tenantId, oldLog, WorkflowListenerLogStatus.SUCCESS);
        if (sameTargetSucceeded.isEmpty()) {
            return false;
        }
        ScopeMatchContext scopeCtx = buildScopeMatchContext(tenantId, oldLog);
        for (WfListenerLogEntity candidate : sameTargetSucceeded) {
            if (!eventSupport.isResponsePayloadParsable(candidate.getResponsePayload())) {
                continue;
            }
            if (!isSameExecutionScopeForRetry(oldLog, candidate, scopeCtx.oldTaskId())) {
                continue;
            }
            if (isSameListenerSlotForRetry(scopeCtx, candidate, false)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 校验指定旧格式事件 ID 下的成功日志是否可安全复用。
     * <p>
     * 若旧日志 {@code requestPayload} 可完整反序列化，必须与当前完整三段输入指纹（表单 + 变量 + 意见）一致才允许复用；
     * 若旧日志 {@code requestPayload} 因旧版截断无法反序列化：
     * 1) 响应载荷同样损坏时返回该记录交由上层按 fail-closed 阻断；
     * 2) {@code NODE_COMPLETE} 事后完成通知允许继续兼容复用；
     * 3) 其他事件（如审批前校验）因截断丢失 {@code variables} 无法证明输入未变，直接返回 null 重新校验。
     *
     * @param lookup          查询上下文参数
     * @param candidateLegacy 待核查的旧格式事件 ID
     * @return 可复用或需阻断的旧成功日志，不可复用时返回 null
     */
    private WfListenerLogEntity checkLegacySucceededLog(LegacyLogLookup lookup, String candidateLegacy) {
        if (candidateLegacy == null || candidateLegacy.isBlank()
                || candidateLegacy.equals(lookup.eventId())) {
            return null;
        }
        WfListenerLogEntity legacy = replaySupport.findSucceededListenerLog(lookup.tenantId(), candidateLegacy);
        if (legacy == null) {
            return null;
        }
        try {
            WorkflowListenerEvent legacyEvent = objectMapper.readValue(
                    legacy.getRequestPayload(), WorkflowListenerEvent.class);
            String legacyDigest = eventSupport.computeInputDigest(
                    legacyEvent.formData(), legacyEvent.variables(), legacyEvent.comment());
            return Objects.equals(lookup.inputDigest(), legacyDigest) ? legacy : null;
        } catch (Exception ex) {
            if (!eventSupport.isResponsePayloadParsable(legacy.getResponsePayload())) {
                return legacy;
            }
            if (lookup.eventType() == WorkflowListenerEventType.NODE_COMPLETE) {
                return legacy;
            }
            return null;
        }
    }

    /**
     * 判断候选 {@code IN_PROGRESS} 日志是否与当前自动续跑触发处于同一执行作用域。
     *
     * @param candidate      候选未确认日志
     * @param eventType      当前事件类型
     * @param currentTaskId  当前审批任务 ID（非任务事件为空串）
     * @param currentExecKey 当前确定性执行作用域键
     * @return 属于同一执行作用域返回 true
     */
    private boolean isSameExecutionScopeForDispatch(
            WfListenerLogEntity candidate,
            WorkflowListenerEventType eventType,
            String currentTaskId,
            String currentExecKey
    ) {
        if (!currentTaskId.isBlank()) {
            String candidateTaskId = eventSupport.extractScalarPrefixFields(candidate.getRequestPayload())
                    .getOrDefault("taskId", "");
            return currentTaskId.equals(candidateTaskId);
        }
        if (eventType == WorkflowListenerEventType.NODE_COMPLETE) {
            if (currentExecKey.isBlank()) {
                return true;
            }
            // 通过完整请求载荷反推候选日志在当前 executionKey 下是否可能对应同一轮节点执行；
            // 若无明确反证，同实例同节点 NODE_COMPLETE 未确认态按 fail-closed 视为同作用域
            WorkflowListenerEvent parsed = eventSupport.parseListenerEventOrNull(candidate.getRequestPayload());
            if (parsed != null && parsed.taskId() != null && !parsed.taskId().isBlank()) {
                return currentExecKey.equals(parsed.taskId().trim());
            }
            return true;
        }
        return true;
    }

    /**
     * 判断候选 {@code IN_PROGRESS} 日志是否属于当前监听器的同一配置槽位（区分同接口多配置）。
     *
     * @param candidate     候选未确认日志
     * @param probe         当前派发查询上下文
     * @param expectedExtra 当前监听器配置的扩展参数
     * @return 属于同一监听器槽位返回 true
     */
    private boolean isSameListenerSlotForDispatch(
            WfListenerLogEntity candidate,
            DispatchInProgressProbe probe,
            Map<String, Object> expectedExtra
    ) {
        WorkflowListenerEvent parsed = eventSupport.parseListenerEventOrNull(candidate.getRequestPayload());
        if (parsed != null) {
            Map<String, Object> candidateExtra = parsed.extraParams() != null ? parsed.extraParams() : Map.of();
            if (!Objects.equals(expectedExtra, candidateExtra)) {
                return false;
            }
            // extraParams 一致时，进一步用候选载荷自身输入校验确定性 eventId 是否归属于当前 specIndex
            WorkflowListenerDispatcher.ListenerTriggerContext ctx = probe.ctx();
            if (ctx.executionKey() != null && !ctx.executionKey().isBlank()
                    && candidate.getEventId() != null && !candidate.getEventId().isBlank()) {
                String candidateDigest = eventSupport.computeInputDigest(
                        parsed.formData(), parsed.variables(), parsed.comment());
                String candidateTwoPart = eventSupport.computeLegacyFormCommentDigest(
                        parsed.formData(), parsed.comment());
                for (String digest : List.of(candidateDigest, candidateTwoPart, "")) {
                    String computed = eventSupport.computeDeterministicEventId(
                            new WorkflowListenerEventSupport.DeterministicEventScope(
                                    probe.tenantId(), ctx.instance().getId(), ctx.node().id(),
                                    ctx.executionKey(), digest),
                            ctx.eventType(), probe.spec(), probe.specIndex());
                    if (candidate.getEventId().equals(computed)) {
                        return true;
                    }
                }
                // 若节点存在多条同接口同参数配置且候选日志命中了其他 specIndex，则排除误拦
                List<WorkflowListenerEventSupport.ListenerSpec> allSpecs =
                        eventSupport.extractListeners(ctx.node(), ctx.eventType());
                for (int i = 0; i < allSpecs.size(); i++) {
                    if (i == probe.specIndex()) {
                        continue;
                    }
                    WorkflowListenerEventSupport.ListenerSpec other = allSpecs.get(i);
                    for (String digest : List.of(candidateDigest, candidateTwoPart, "")) {
                        String otherId = eventSupport.computeDeterministicEventId(
                                new WorkflowListenerEventSupport.DeterministicEventScope(
                                        probe.tenantId(), ctx.instance().getId(), ctx.node().id(),
                                        ctx.executionKey(), digest),
                                ctx.eventType(), other, i);
                        if (candidate.getEventId().equals(otherId)) {
                            return false;
                        }
                    }
                }
            }
            return true;
        }
        // 请求载荷损坏无法解析时，按 fail-closed 视为同槽位命中
        return true;
    }

    /**
     * 按同实例、同节点、同事件类型、同目标接口与指定状态查询监听器日志。
     *
     * @param tenantId 租户 ID
     * @param refLog   参照日志实体
     * @param status   目标日志状态
     * @return 匹配的日志列表
     */
    private List<WfListenerLogEntity> querySameTargetLogsByStatus(
            String tenantId,
            WfListenerLogEntity refLog,
            WorkflowListenerLogStatus status
    ) {
        List<WfListenerLogEntity> list = logMapper.selectList(
                new LambdaQueryWrapper<WfListenerLogEntity>()
                        .eq(WfListenerLogEntity::getTenantId, tenantId)
                        .eq(WfListenerLogEntity::getInstanceId, refLog.getInstanceId())
                        .eq(WfListenerLogEntity::getNodeId, refLog.getNodeId())
                        .eq(WfListenerLogEntity::getEventType, refLog.getEventType())
                        .eq(WfListenerLogEntity::getTargetType, refLog.getTargetType())
                        .eq(WfListenerLogEntity::getTargetService, eventSupport.asString(refLog.getTargetService()))
                        .eq(WfListenerLogEntity::getHandlerCode, eventSupport.asString(refLog.getHandlerCode()))
                        .eq(WfListenerLogEntity::getEndpointCode, eventSupport.asString(refLog.getEndpointCode()))
                        .eq(WfListenerLogEntity::getStatus, status.name())
        );
        return list != null ? list : List.of();
    }

    /**
     * 构建手工重试同作用域与同槽位比对上下文。
     *
     * @param tenantId 租户 ID
     * @param oldLog   待重试的旧日志
     * @return 比对上下文
     */
    private ScopeMatchContext buildScopeMatchContext(String tenantId, WfListenerLogEntity oldLog) {
        Map<String, String> prefixFields = eventSupport.extractScalarPrefixFields(oldLog.getRequestPayload());
        String oldTaskId = prefixFields.getOrDefault("taskId", "");
        WorkflowListenerEvent oldEvent = eventSupport.parseListenerEventOrNull(oldLog.getRequestPayload());
        WfInstanceEntity inst = (instanceMapper != null && oldLog.getInstanceId() != null)
                ? instanceMapper.selectOne(new LambdaQueryWrapper<WfInstanceEntity>()
                .eq(WfInstanceEntity::getTenantId, tenantId)
                .eq(WfInstanceEntity::getId, oldLog.getInstanceId()))
                : null;
        WorkflowGraph.WorkflowNode node = (inst != null)
                ? replaySupport.loadNodeFromVersionSnapshot(tenantId, inst, oldLog.getNodeId())
                : null;
        WorkflowListenerEventType eventType = WorkflowListenerEventType.parseOrNull(oldLog.getEventType());
        List<WorkflowListenerEventSupport.ListenerSpec> allSpecs = (node != null && eventType != null)
                ? eventSupport.extractListeners(node, eventType)
                : List.of();
        List<WfNodeExecutionEntity> nodeExecutions = (inst != null)
                ? replaySupport.loadNodeExecutions(tenantId, inst.getId(), oldLog.getNodeId())
                : List.of();
        int oldSpecIndex = resolveSpecIndexFromLog(
                tenantId, oldLog, oldEvent, new ReplayScopeData(inst, allSpecs, nodeExecutions));
        return new ScopeMatchContext(
                tenantId, oldLog, oldTaskId, oldEvent, oldSpecIndex, inst, allSpecs, nodeExecutions);
    }

    /**
     * 判断候选日志与待重试日志是否处于同一执行作用域（相同审批任务或同节点执行轮次）。
     *
     * @param oldLog    待重试日志
     * @param candidate 候选日志
     * @param oldTaskId 待重试日志的 taskId
     * @return 同一执行作用域返回 true
     */
    private boolean isSameExecutionScopeForRetry(
            WfListenerLogEntity oldLog,
            WfListenerLogEntity candidate,
            String oldTaskId
    ) {
        if (!oldTaskId.isBlank()) {
            String candidateTaskId = eventSupport.extractScalarPrefixFields(candidate.getRequestPayload())
                    .getOrDefault("taskId", "");
            return oldTaskId.equals(candidateTaskId);
        }
        if (WorkflowListenerEventType.NODE_COMPLETE.name().equalsIgnoreCase(oldLog.getEventType())) {
            if (oldLog.getCreatedAt() == null || candidate.getCreatedAt() == null
                    || !candidate.getCreatedAt().isBefore(oldLog.getCreatedAt())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 判断候选日志与待重试日志是否归属于节点上的同一监听器配置槽位（区分共用同一接口的多条监听配置）。
     *
     * @param scopeCtx           同作用域比对上下文
     * @param candidate          候选日志
     * @param failClosedOnUnkown 无法解析槽位时是否按 fail-closed 视为同槽位（IN_PROGRESS 传 true，SUCCESS 传 false）
     * @return 属于同一监听器配置槽位返回 true
     */
    private boolean isSameListenerSlotForRetry(
            ScopeMatchContext scopeCtx,
            WfListenerLogEntity candidate,
            boolean failClosedOnUnkown
    ) {
        if (scopeCtx.oldLog().getEventId() != null && !scopeCtx.oldLog().getEventId().isBlank()
                && scopeCtx.oldLog().getEventId().equals(candidate.getEventId())) {
            return true;
        }
        WorkflowListenerEvent candidateEvent = eventSupport.parseListenerEventOrNull(candidate.getRequestPayload());
        int candidateSpecIndex = resolveSpecIndexFromLog(
                scopeCtx.tenantId(),
                candidate,
                candidateEvent,
                new ReplayScopeData(scopeCtx.instance(), scopeCtx.allSpecs(), scopeCtx.nodeExecutions()));
        if (scopeCtx.oldSpecIndex() >= 0 && candidateSpecIndex >= 0) {
            return scopeCtx.oldSpecIndex() == candidateSpecIndex;
        }
        if (scopeCtx.oldEvent() != null && candidateEvent != null) {
            Map<String, Object> oldExtra = scopeCtx.oldEvent().extraParams() != null
                    ? scopeCtx.oldEvent().extraParams()
                    : Map.of();
            Map<String, Object> candExtra = candidateEvent.extraParams() != null
                    ? candidateEvent.extraParams()
                    : Map.of();
            return Objects.equals(oldExtra, candExtra);
        }
        return failClosedOnUnkown;
    }

    /**
     * 基于日志自身事件载荷与版本快照反向精确解析监听器配置下标 {@code specIndex}。
     *
     * @param tenantId  租户 ID
     * @param logEntity 目标日志实体
     * @param parsed    已解析的事件载荷（可为 null）
     * @param scopeData 流程实例与版本快照只读数据
     * @return 配置下标，无法定位返回 -1
     */
    private int resolveSpecIndexFromLog(
            String tenantId,
            WfListenerLogEntity logEntity,
            WorkflowListenerEvent parsed,
            ReplayScopeData scopeData
    ) {
        if (scopeData.instance() == null || scopeData.allSpecs().isEmpty()
                || logEntity.getEventId() == null || logEntity.getEventId().isBlank()) {
            return -1;
        }
        WorkflowListenerEventType eventType = WorkflowListenerEventType.parseOrNull(logEntity.getEventType());
        if (eventType == null) {
            return -1;
        }
        // 1. 若日志自身请求载荷完整，优先用其自身输入指纹反推精确 specIndex（不受后续变量/表单变更影响）
        if (parsed != null) {
            Set<String> candidateKeys = new LinkedHashSet<>();
            if (parsed.taskId() != null && !parsed.taskId().isBlank()) {
                candidateKeys.add(parsed.taskId().trim());
            }
            for (WfNodeExecutionEntity exec : scopeData.nodeExecutions()) {
                if (exec.getId() != null) {
                    candidateKeys.add(exec.getId().toString());
                }
            }
            String fullDigest = eventSupport.computeInputDigest(
                    parsed.formData(), parsed.variables(), parsed.comment());
            String twoPartDigest = eventSupport.computeLegacyFormCommentDigest(
                    parsed.formData(), parsed.comment());
            for (String digest : List.of(fullDigest, twoPartDigest, "")) {
                for (String execKey : candidateKeys) {
                    WorkflowListenerEventSupport.DeterministicEventScope scope =
                            new WorkflowListenerEventSupport.DeterministicEventScope(
                                    tenantId, scopeData.instance().getId(), logEntity.getNodeId(), execKey, digest);
                    for (int i = 0; i < scopeData.allSpecs().size(); i++) {
                        String computed = eventSupport.computeDeterministicEventId(
                                scope, eventType, scopeData.allSpecs().get(i), i);
                        if (logEntity.getEventId().equals(computed)) {
                            return i;
                        }
                    }
                }
            }
        }
        // 2. 退化走基于实例当前快照的通用反向匹配
        Map<String, String> prefixFields = eventSupport.extractScalarPrefixFields(logEntity.getRequestPayload());
        WorkflowListenerReplaySnapshotSupport.SpecMatchResult match = replaySupport.matchListenerSpecForReplay(
                new WorkflowListenerReplaySnapshotSupport.ReplayMatchInput(
                        tenantId, scopeData.instance(), logEntity, scopeData.allSpecs()),
                scopeData.nodeExecutions(),
                prefixFields);
        return match.specIndex();
    }
}
