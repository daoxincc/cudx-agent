package com.cudx.cloud.workflow.listener;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cudx.cloud.api.workflow.enums.ControlledActionStatus;
import com.cudx.cloud.api.workflow.enums.ControlledActionWritebackStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowListenerEventType;
import com.cudx.cloud.api.workflow.enums.WorkflowListenerExecMode;
import com.cudx.cloud.api.workflow.enums.WorkflowListenerTargetType;
import com.cudx.cloud.api.workflow.listener.WorkflowListenerEvent;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfListenerLogEntity;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import com.cudx.cloud.workflow.enums.WorkflowListenerLogStatus;
import com.cudx.cloud.workflow.mapper.WfControlledActionMapper;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.WfListenerLogMapper;
import com.cudx.cloud.workflow.mapper.WfNodeExecutionMapper;
import com.cudx.cloud.workflow.controlledaction.WorkflowBusinessWritebackHandler;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 工作流业务监听器历史快照重放协作者。
 * <p>
 * 负责在旧版本截断导致 {@code request_payload} 损坏时，结合流程实例、发布版本快照、
 * 节点执行记录与受控动作确认回执重建权威 {@link WorkflowListenerEvent}，并提供成功日志基础检索能力。
 */
@Slf4j
final class WorkflowListenerReplaySnapshotSupport {

    private final WorkflowListenerEventSupport eventSupport;
    private final ObjectMapper objectMapper;
    private final WfListenerLogMapper logMapper;
    private final WfInstanceMapper instanceMapper;
    private final WfDefinitionVersionMapper definitionVersionMapper;
    private final WfNodeExecutionMapper nodeExecutionMapper;
    private final WfControlledActionMapper controlledActionMapper;

    /**
     * 构造历史快照重放协作者所需的只读数据源封装。
     *
     * @param logMapper               监听日志 Mapper
     * @param instanceMapper          流程实例 Mapper
     * @param definitionVersionMapper 流程定义版本 Mapper
     * @param nodeExecutionMapper     节点执行记录 Mapper
     * @param controlledActionMapper  受控动作 Mapper
     */
    record SnapshotMappers(
            WfListenerLogMapper logMapper,
            WfInstanceMapper instanceMapper,
            WfDefinitionVersionMapper definitionVersionMapper,
            WfNodeExecutionMapper nodeExecutionMapper,
            WfControlledActionMapper controlledActionMapper
    ) {}

    /**
     * 截断日志重放匹配上下文输入。
     *
     * @param tenantId 租户 ID
     * @param instance 流程实例实体
     * @param oldLog   待重试的旧监听日志
     * @param allSpecs 节点上该事件类型的全部启用监听器规格
     */
    record ReplayMatchInput(
            String tenantId,
            WfInstanceEntity instance,
            WfListenerLogEntity oldLog,
            List<WorkflowListenerEventSupport.ListenerSpec> allSpecs
    ) {}

    /**
     * 截断日志反向匹配监听器规格的定位结果。
     *
     * @param spec         命中的监听器规格
     * @param specIndex    监听器在节点配置中的下标（未命中为 -1）
     * @param executionKey 反向匹配出的确定性执行作用域键
     * @param inputDigest  反向匹配命中的输入指纹（命中旧版无指纹格式时为空串）
     * @param ambiguous    是否存在无法消解的多配置歧义
     */
    record SpecMatchResult(
            WorkflowListenerEventSupport.ListenerSpec spec,
            int specIndex,
            String executionKey,
            String inputDigest,
            boolean ambiguous
    ) {}

    /**
     * 构造历史快照重放协作者。
     *
     * @param eventSupport 事件与指纹协作者
     * @param objectMapper Jackson 对象映射器
     * @param mappers      只读数据源 Mapper 集合
     */
    WorkflowListenerReplaySnapshotSupport(
            WorkflowListenerEventSupport eventSupport,
            ObjectMapper objectMapper,
            SnapshotMappers mappers
    ) {
        this.eventSupport = eventSupport;
        this.objectMapper = objectMapper;
        this.logMapper = mappers.logMapper();
        this.instanceMapper = mappers.instanceMapper();
        this.definitionVersionMapper = mappers.definitionVersionMapper();
        this.nodeExecutionMapper = mappers.nodeExecutionMapper();
        this.controlledActionMapper = mappers.controlledActionMapper();
    }

    /**
     * 解析手工重试所需的监听事件载荷；若旧版本截断导致 {@code request_payload} 无法反序列化，
     * 则基于流程实例与发布版本快照重建完整事件载荷，打通存量双截断日志的恢复闭环。
     *
     * @param tenantId 租户 ID
     * @param oldLog   待重试的历史监听日志实体
     * @return 解析或重建得到的完整监听事件对象
     */
    WorkflowListenerEvent resolveEventForRetry(String tenantId, WfListenerLogEntity oldLog) {
        try {
            return objectMapper.readValue(oldLog.getRequestPayload(), WorkflowListenerEvent.class);
        } catch (Exception parseEx) {
            WorkflowListenerEvent rebuilt = rebuildEventFromInstanceSnapshot(tenantId, oldLog);
            if (rebuilt != null) {
                log.warn("已基于流程实例快照重建截断的监听器请求载荷: logId={}, eventId={}, instanceId={}",
                        oldLog.getId(), oldLog.getEventId(), oldLog.getInstanceId());
                return rebuilt;
            }
            // 原始事件载荷解析失败，无法重放：{0}
            throw BusinessException.of(WorkflowErrorCode.LISTENER_PAYLOAD_PARSE_FAILED, parseEx.getMessage());
        }
    }

    /**
     * 按租户、流程实例与节点 ID 倒序加载节点执行记录列表，供截断日志重放反向定位作用域。
     *
     * @param tenantId   租户 ID
     * @param instanceId 流程实例 ID
     * @param nodeId     节点 ID
     * @return 节点执行记录列表
     */
    List<WfNodeExecutionEntity> loadNodeExecutions(String tenantId, UUID instanceId, String nodeId) {
        if (nodeExecutionMapper == null || instanceId == null || nodeId == null || nodeId.isBlank()) {
            return List.of();
        }
        List<WfNodeExecutionEntity> list = nodeExecutionMapper.selectList(
                new LambdaQueryWrapper<WfNodeExecutionEntity>()
                        .eq(WfNodeExecutionEntity::getTenantId, tenantId)
                        .eq(WfNodeExecutionEntity::getInstanceId, instanceId)
                        .eq(WfNodeExecutionEntity::getNodeId, nodeId)
                        .orderByDesc(WfNodeExecutionEntity::getStartedAt)
        );
        return list != null ? list : List.of();
    }

    /**
     * 通过确定性 {@code eventId} 反向精确匹配节点上的监听器配置及下标 {@code specIndex}，
     * 避免同节点配置多个同目标接口的监听器时拿错 {@code extraParams}；存在歧义且无法定位时按 fail-closed 拒绝。
     *
     * @param input          截断日志重放匹配上下文输入
     * @param nodeExecutions 该节点的历史执行记录列表
     * @param prefixFields   从截断 JSON 前缀中提取的标量字段映射
     * @return 监听器规格匹配定位结果
     */
    SpecMatchResult matchListenerSpecForReplay(
            ReplayMatchInput input,
            List<WfNodeExecutionEntity> nodeExecutions,
            Map<String, String> prefixFields
    ) {
        List<WorkflowListenerEventSupport.ListenerSpec> allSpecs = input.allSpecs();
        if (allSpecs.isEmpty()) {
            return new SpecMatchResult(null, -1, null, "", false);
        }
        WfListenerLogEntity oldLog = input.oldLog();
        WorkflowListenerEventType eventType = WorkflowListenerEventType.parseOrNull(oldLog.getEventType());
        if (eventType == null) {
            return new SpecMatchResult(null, -1, null, "", false);
        }
        WorkflowListenerTargetType targetType = WorkflowListenerTargetType.parseOrDefault(oldLog.getTargetType());
        String targetService = eventSupport.asString(oldLog.getTargetService());
        String handlerCode = eventSupport.asString(oldLog.getHandlerCode());
        String endpointCode = eventSupport.asString(oldLog.getEndpointCode());

        List<Integer> matchingIndices = new ArrayList<>();
        for (int i = 0; i < allSpecs.size(); i++) {
            WorkflowListenerEventSupport.ListenerSpec spec = allSpecs.get(i);
            if (spec.targetType() == targetType
                    && targetService.equals(eventSupport.asString(spec.targetService()))
                    && handlerCode.equals(eventSupport.asString(spec.handlerCode()))
                    && endpointCode.equals(eventSupport.asString(spec.endpointCode()))) {
                matchingIndices.add(i);
            }
        }
        if (matchingIndices.isEmpty()) {
            return new SpecMatchResult(null, -1, null, "", false);
        }

        // 1. 优先用候选 executionKey（节点执行 ID / 任务 ID）与 specIndex 反向精确匹配确定性 eventId
        //    先按含当前输入指纹的新格式匹配，再兼容历史不含输入指纹的旧格式
        Set<String> candidateKeys = new LinkedHashSet<>();
        for (WfNodeExecutionEntity exec : nodeExecutions) {
            if (exec.getId() != null) {
                candidateKeys.add(exec.getId().toString());
            }
        }
        String taskId = prefixFields.getOrDefault("taskId", "");
        if (!taskId.isBlank()) {
            candidateKeys.add(taskId.trim());
        }
        String targetEventId = eventSupport.asString(oldLog.getEventId());
        if (!targetEventId.isBlank()) {
            Map<String, Object> instFormData = eventSupport.readJsonMap(input.instance().getFormData());
            Map<String, Object> instVars = eventSupport.readJsonMap(input.instance().getVariables());
            String comment = prefixFields.getOrDefault("comment", "");
            String fullInputDigest = eventSupport.computeInputDigest(instFormData, instVars, comment);
            String legacyFormCommentDigest = eventSupport.computeLegacyFormCommentDigest(instFormData, comment);
            List<String> candidateDigests = List.of(fullInputDigest, legacyFormCommentDigest, "");
            for (String digest : candidateDigests) {
                for (String execKey : candidateKeys) {
                    WorkflowListenerEventSupport.DeterministicEventScope scope =
                            new WorkflowListenerEventSupport.DeterministicEventScope(
                                    input.tenantId(), input.instance().getId(), oldLog.getNodeId(), execKey, digest);
                    for (int idx : matchingIndices) {
                        String computed = eventSupport.computeDeterministicEventId(
                                scope, eventType, allSpecs.get(idx), idx);
                        if (targetEventId.equals(computed)) {
                            return new SpecMatchResult(allSpecs.get(idx), idx, execKey, digest, false);
                        }
                    }
                }
            }
        }

        // 2. 无法通过确定性 eventId 命中时，仅在唯一匹配或所有匹配项 extraParams 完全一致时放行
        if (matchingIndices.size() == 1) {
            int onlyIdx = matchingIndices.getFirst();
            return new SpecMatchResult(allSpecs.get(onlyIdx), onlyIdx, null, "", false);
        }
        Map<String, Object> firstExtra = allSpecs.get(matchingIndices.getFirst()).extraParams();
        boolean allIdentical = true;
        for (int i = 1; i < matchingIndices.size(); i++) {
            if (!Objects.equals(firstExtra, allSpecs.get(matchingIndices.get(i)).extraParams())) {
                allIdentical = false;
                break;
            }
        }
        if (!allIdentical) {
            return new SpecMatchResult(null, -1, null, "", true);
        }
        int firstIdx = matchingIndices.getFirst();
        return new SpecMatchResult(allSpecs.get(firstIdx), firstIdx, null, "", false);
    }

    /**
     * 从流程实例绑定的发布版本快照中加载指定节点定义，用于重建截断的监听事件载荷。
     *
     * @param tenantId 租户 ID
     * @param inst     流程实例实体
     * @param nodeId   节点 ID
     * @return 节点定义对象，未找到或解析失败返回 null
     */
    WorkflowGraph.WorkflowNode loadNodeFromVersionSnapshot(
            String tenantId,
            WfInstanceEntity inst,
            String nodeId
    ) {
        if (definitionVersionMapper == null || inst.getDefinitionId() == null || inst.getVersion() == null
                || nodeId == null || nodeId.isBlank()) {
            return null;
        }
        WfDefinitionVersionEntity ver = definitionVersionMapper.selectOne(
                new LambdaQueryWrapper<WfDefinitionVersionEntity>()
                        .eq(WfDefinitionVersionEntity::getTenantId, tenantId)
                        .eq(WfDefinitionVersionEntity::getDefinitionId, inst.getDefinitionId())
                        .eq(WfDefinitionVersionEntity::getVersion, inst.getVersion())
        );
        if (ver == null || ver.getGraphJson() == null || ver.getGraphJson().isBlank()) {
            return null;
        }
        try {
            WorkflowGraph graph = objectMapper.readValue(ver.getGraphJson(), WorkflowGraph.class);
            return graph != null ? graph.findNode(nodeId) : null;
        } catch (Exception ex) {
            log.warn("监听器重放时解析流程版本流程图快照失败: definitionId={}, version={}, error={}",
                    inst.getDefinitionId(), inst.getVersion(), ex.getMessage());
            return null;
        }
    }

    /**
     * 查询同租户同确定性 {@code eventId} 是否已有独立事务落库的 {@code SUCCESS} 审计记录。
     * <p>
     * 若存在多条 {@code SUCCESS} 记录，优先返回响应载荷完好可解析的记录（兼容旧版截断日志手工重放修复后存在多条记录的场景）；
     * 若全部 {@code SUCCESS} 记录的响应载荷均已损坏，则返回首条损坏记录交由上层按 fail-closed 阻断。
     *
     * @param tenantId 租户 ID
     * @param eventId  事件 ID
     * @return 命中的成功状态监听日志，不存在时返回 null
     */
    WfListenerLogEntity findSucceededListenerLog(String tenantId, String eventId) {
        List<WfListenerLogEntity> logs = listSucceededListenerLogs(tenantId, eventId);
        if (logs.isEmpty()) {
            return null;
        }
        for (WfListenerLogEntity candidate : logs) {
            if (eventSupport.isResponsePayloadParsable(candidate.getResponsePayload())) {
                return candidate;
            }
        }
        return logs.getFirst();
    }

    /**
     * 查询同租户同 {@code eventId} 是否存在响应载荷完好可解析的 {@code SUCCESS} 审计记录。
     *
     * @param tenantId 租户 ID
     * @param eventId  事件 ID
     * @return 响应载荷完好的成功监听日志，不存在时返回 null
     */
    WfListenerLogEntity findUsableSucceededListenerLog(String tenantId, String eventId) {
        List<WfListenerLogEntity> logs = listSucceededListenerLogs(tenantId, eventId);
        for (WfListenerLogEntity candidate : logs) {
            if (eventSupport.isResponsePayloadParsable(candidate.getResponsePayload())) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * 判断指定监听日志是否已成功执行且响应载荷完好可解析。
     *
     * @param logEntity 监听日志实体
     * @return 成功且载荷完好返回 true
     */
    boolean isUsableSucceededLog(WfListenerLogEntity logEntity) {
        return logEntity != null
                && WorkflowListenerLogStatus.SUCCESS.name().equalsIgnoreCase(logEntity.getStatus())
                && eventSupport.isResponsePayloadParsable(logEntity.getResponsePayload());
    }

    /**
     * 查询同租户同事件 ID 下全部状态为 SUCCESS 的监听器执行日志。
     *
     * @param tenantId 租户 ID
     * @param eventId  事件 ID
     * @return 成功状态日志列表
     */
    private List<WfListenerLogEntity> listSucceededListenerLogs(String tenantId, String eventId) {
        if (logMapper == null || eventId == null || eventId.isBlank()) {
            return List.of();
        }
        List<WfListenerLogEntity> logs = logMapper.selectList(
                new LambdaQueryWrapper<WfListenerLogEntity>()
                        .eq(WfListenerLogEntity::getTenantId, tenantId)
                        .eq(WfListenerLogEntity::getEventId, eventId)
                        .eq(WfListenerLogEntity::getStatus, WorkflowListenerLogStatus.SUCCESS.name())
        );
        return logs != null ? logs : List.of();
    }

    /**
     * 当历史日志的 {@code request_payload} 因旧版截断损坏时，结合 {@code wf_instance}、
     * {@code wf_definition_version} 快照、{@code wf_node_execution}、{@code wf_controlled_action}
     * 及截断前缀中的标量字段重建权威 {@link WorkflowListenerEvent}。
     *
     * @param tenantId 租户 ID
     * @param oldLog   待重试的历史监听日志实体
     * @return 重建后的监听事件对象，无法安全重建时返回 null
     */
    private WorkflowListenerEvent rebuildEventFromInstanceSnapshot(String tenantId, WfListenerLogEntity oldLog) {
        if (instanceMapper == null || oldLog.getInstanceId() == null) {
            return null;
        }
        WfInstanceEntity inst = instanceMapper.selectOne(
                new LambdaQueryWrapper<WfInstanceEntity>()
                        .eq(WfInstanceEntity::getTenantId, tenantId)
                        .eq(WfInstanceEntity::getId, oldLog.getInstanceId())
        );
        if (inst == null) {
            return null;
        }
        Map<String, String> prefixFields = eventSupport.extractScalarPrefixFields(oldLog.getRequestPayload());
        WorkflowGraph.WorkflowNode node = loadNodeFromVersionSnapshot(tenantId, inst, oldLog.getNodeId());
        WorkflowListenerEventType eventType = WorkflowListenerEventType.parseOrNull(oldLog.getEventType());
        List<WorkflowListenerEventSupport.ListenerSpec> allSpecs = (node != null && eventType != null)
                ? eventSupport.extractListeners(node, eventType)
                : List.of();
        List<WfNodeExecutionEntity> nodeExecutions = loadNodeExecutions(tenantId, inst.getId(), oldLog.getNodeId());

        SpecMatchResult specMatch = matchListenerSpecForReplay(
                new ReplayMatchInput(tenantId, inst, oldLog, allSpecs),
                nodeExecutions,
                prefixFields
        );
        if (specMatch.ambiguous()) {
            log.warn("截断日志重放时命中多个存在差异的监听器配置，按 fail-closed 拒绝重建: logId={}, eventId={}, nodeId={}",
                    oldLog.getId(), oldLog.getEventId(), oldLog.getNodeId());
            return null;
        }

        String nodeType = (node != null && node.type() != null)
                ? node.type()
                : prefixFields.getOrDefault("nodeType", "");
        String nodeName = (oldLog.getNodeName() != null && !oldLog.getNodeName().isBlank())
                ? oldLog.getNodeName()
                : (node != null && node.label() != null ? node.label() : eventSupport.asString(oldLog.getNodeId()));
        Map<String, Object> extraParams = (specMatch.spec() != null && specMatch.spec().extraParams() != null)
                ? specMatch.spec().extraParams()
                : Map.of();
        WfControlledActionEntity confirmedAction = (eventType == WorkflowListenerEventType.NODE_COMPLETE
                && controlledActionMapper != null)
                ? resolveConfirmedActionForNode(tenantId, inst.getId(), specMatch.executionKey(), nodeExecutions)
                : null;
        Map<String, Object> variables = enrichVariablesForReplay(
                new ReplayMatchInput(tenantId, inst, oldLog, allSpecs),
                specMatch,
                confirmedAction
        );
        String bizKey = (inst.getBizKey() != null && !inst.getBizKey().isBlank())
                ? inst.getBizKey()
                : (confirmedAction != null ? WorkflowBusinessWritebackHandler.resolveBizObjectId(confirmedAction) : "");

        return new WorkflowListenerEvent(
                oldLog.getEventId(),
                oldLog.getEventType(),
                tenantId,
                inst.getOrgId() != null ? inst.getOrgId().toString() : "",
                inst.getId().toString(),
                bizKey,
                inst.getFlowCode() != null ? inst.getFlowCode() : "",
                inst.getFlowName() != null ? inst.getFlowName() : "",
                oldLog.getNodeId(),
                nodeName,
                nodeType,
                prefixFields.getOrDefault("taskId", ""),
                prefixFields.getOrDefault("operatorId", ""),
                prefixFields.getOrDefault("operatorName", ""),
                prefixFields.getOrDefault("comment", ""),
                eventSupport.readJsonMap(inst.getFormData()),
                variables,
                extraParams
        );
    }

    /**
     * 补齐因外层事务回滚尚未落库到 {@code wf_instance.variables} 的节点受控动作回执、业务回写结果与前序已成功同步监听器回写变量；
     * 若前序同步监听器存在响应载荷损坏的 {@code SUCCESS} 日志，按 fail-closed 立即阻断，强制先按序修复前序日志再重放后续日志。
     *
     * @param input           截断日志重放匹配上下文输入
     * @param specMatch       反向匹配得到的监听器规格定位结果
     * @param confirmedAction 关联节点已确认生效的受控动作实体（可为 null）
     * @return 补齐后的流程变量映射
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> enrichVariablesForReplay(
            ReplayMatchInput input,
            SpecMatchResult specMatch,
            WfControlledActionEntity confirmedAction
    ) {
        Map<String, Object> variables = eventSupport.readJsonMap(input.instance().getVariables());
        WfListenerLogEntity oldLog = input.oldLog();
        WorkflowListenerEventType eventType = WorkflowListenerEventType.parseOrNull(oldLog.getEventType());

        // 1. 若为 NODE_COMPLETE，补齐受控动作确认回执与两处业务回写结果（节点输出 + 实例变量）
        if (eventType == WorkflowListenerEventType.NODE_COMPLETE
                && confirmedAction != null && oldLog.getNodeId() != null && !oldLog.getNodeId().isBlank()) {
            OffsetDateTime writebackAt = confirmedAction.getUpdatedAt() != null
                    ? confirmedAction.getUpdatedAt()
                    : OffsetDateTime.now();
            Map<String, Object> bizWritebackRecord =
                    WorkflowBusinessWritebackHandler.buildWritebackRecord(confirmedAction, writebackAt);
            if (!hasSameActionWriteback(variables, confirmedAction)) {
                WorkflowBusinessWritebackHandler.applyWritebackToVariables(variables, confirmedAction, bizWritebackRecord);
            }

            Map<String, Object> nodeOutput = new LinkedHashMap<>();
            Object existing = variables.get(oldLog.getNodeId());
            if (existing instanceof Map<?, ?> existingMap) {
                nodeOutput.putAll((Map<String, Object>) existingMap);
            }
            nodeOutput.putIfAbsent("actionId", confirmedAction.getId().toString());
            nodeOutput.putIfAbsent("externalReceiptId",
                    confirmedAction.getExternalReceiptId() != null ? confirmedAction.getExternalReceiptId() : "");
            nodeOutput.putIfAbsent("writebackStatus", ControlledActionWritebackStatus.DONE.name());
            nodeOutput.putIfAbsent("businessWriteback", bizWritebackRecord);
            variables.put(oldLog.getNodeId(), nodeOutput);
        }

        // 2. 若精确命中了 specIndex > 0，按顺序合并前序同步监听器尚未落库的回写变量；
        //    若前序存在响应载荷损坏的 SUCCESS 日志，直接 fail-closed 报错，防止带着缺失变量重放后续监听器
        if (eventType != null && specMatch.specIndex() > 0
                && specMatch.executionKey() != null && !specMatch.executionKey().isBlank()) {
            WorkflowListenerEventSupport.DeterministicEventScope scope =
                    new WorkflowListenerEventSupport.DeterministicEventScope(
                            input.tenantId(), input.instance().getId(), oldLog.getNodeId(),
                            specMatch.executionKey(), specMatch.inputDigest());
            for (int i = 0; i < specMatch.specIndex(); i++) {
                WorkflowListenerEventSupport.ListenerSpec prevSpec = input.allSpecs().get(i);
                if (prevSpec.execMode() == WorkflowListenerExecMode.ASYNC) {
                    continue;
                }
                String prevEventId = eventSupport.computeDeterministicEventId(scope, eventType, prevSpec, i);
                WfListenerLogEntity prevLog = findSucceededListenerLog(input.tenantId(), prevEventId);
                if (prevLog != null) {
                    Map<String, Object> prevVars = eventSupport.extractResultVariables(
                            prevEventId, prevLog.getResponsePayload());
                    if (!prevVars.isEmpty()) {
                        variables.putAll(prevVars);
                    }
                }
            }
        }
        return variables;
    }

    /**
     * 判断流程变量中是否已包含同一受控动作的业务回写记录，避免重复覆盖。
     *
     * @param variables 流程上下文变量 Map
     * @param action    已确认生效的受控动作实体
     * @return 已存在相同 actionId 回写记录返回 true
     */
    private boolean hasSameActionWriteback(Map<String, Object> variables, WfControlledActionEntity action) {
        Object writebacksObj = variables.get("businessWriteback");
        if (!(writebacksObj instanceof Map<?, ?> writebacks)) {
            return false;
        }
        String bizObjectId = WorkflowBusinessWritebackHandler.resolveBizObjectId(action);
        Object entryObj = writebacks.get(bizObjectId);
        if (!(entryObj instanceof Map<?, ?> entry)) {
            return false;
        }
        return Objects.equals(action.getId().toString(), entry.get("actionId"));
    }

    /**
     * 查找指定节点执行记录关联的已确认生效（CONFIRMED / RECONCILED_CONFIRMED）受控动作。
     *
     * @param tenantId       租户 ID
     * @param instanceId     流程实例 ID
     * @param executionKey   优先精确匹配的节点执行 ID 字符串
     * @param nodeExecutions 节点历史执行记录列表
     * @return 最近一次已确认生效的受控动作，未找到返回 null
     */
    private WfControlledActionEntity resolveConfirmedActionForNode(
            String tenantId,
            UUID instanceId,
            String executionKey,
            List<WfNodeExecutionEntity> nodeExecutions
    ) {
        UUID exactExecId = eventSupport.parseUuidOrNull(executionKey);
        if (exactExecId != null) {
            List<WfControlledActionEntity> byExec = controlledActionMapper.selectList(
                    new LambdaQueryWrapper<WfControlledActionEntity>()
                            .eq(WfControlledActionEntity::getTenantId, tenantId)
                            .eq(WfControlledActionEntity::getInstanceId, instanceId)
                            .eq(WfControlledActionEntity::getNodeExecutionId, exactExecId)
                            .in(WfControlledActionEntity::getStatus, List.of(
                                    ControlledActionStatus.CONFIRMED.name(),
                                    ControlledActionStatus.RECONCILED_CONFIRMED.name()))
                            .orderByDesc(WfControlledActionEntity::getUpdatedAt)
            );
            if (byExec != null && !byExec.isEmpty()) {
                return byExec.getFirst();
            }
        }
        if (nodeExecutions == null || nodeExecutions.isEmpty()) {
            return null;
        }
        List<UUID> execIds = nodeExecutions.stream()
                .map(WfNodeExecutionEntity::getId)
                .filter(Objects::nonNull)
                .toList();
        if (execIds.isEmpty()) {
            return null;
        }
        List<WfControlledActionEntity> byNode = controlledActionMapper.selectList(
                new LambdaQueryWrapper<WfControlledActionEntity>()
                        .eq(WfControlledActionEntity::getTenantId, tenantId)
                        .eq(WfControlledActionEntity::getInstanceId, instanceId)
                        .in(WfControlledActionEntity::getNodeExecutionId, execIds)
                        .in(WfControlledActionEntity::getStatus, List.of(
                                ControlledActionStatus.CONFIRMED.name(),
                                ControlledActionStatus.RECONCILED_CONFIRMED.name()))
                        .orderByDesc(WfControlledActionEntity::getUpdatedAt)
        );
        return (byNode != null && !byNode.isEmpty()) ? byNode.getFirst() : null;
    }
}
