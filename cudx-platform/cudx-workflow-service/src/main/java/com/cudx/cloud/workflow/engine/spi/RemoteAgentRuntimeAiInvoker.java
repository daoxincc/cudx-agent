package com.cudx.cloud.workflow.engine.spi;

import com.cudx.cloud.api.workflow.ai.WorkflowAiCitation;
import com.cudx.cloud.api.workflow.ai.WorkflowAiExecutionClient;
import com.cudx.cloud.api.workflow.ai.WorkflowAiInvokeMode;
import com.cudx.cloud.api.workflow.ai.WorkflowAiInvokeRequest;
import com.cudx.cloud.api.workflow.ai.WorkflowAiInvokeResponse;
import com.cudx.cloud.api.workflow.ai.WorkflowAiToolCall;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.workflow.entity.WfDefinitionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.mapper.WfDefinitionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 基于 {@code cudx-workflow-api} 平台侧最小 AI 契约的默认远程 AI 执行 SPI 适配器。
 * <p>
 * 由 {@link WorkflowAiSpiConfiguration} 通过 {@code @ConditionalOnMissingBean} 条件装配，
 * 以便未来接入外部插件化 SPI 实现时无缝覆盖。
 */
@Slf4j
public class RemoteAgentRuntimeAiInvoker implements WorkflowAiInvoker {

    private static final String CALLER_WORKFLOW = "WORKFLOW";
    private static final ObjectMapper JSON_MAPPER = new ObjectMapper();

    private final WorkflowAiExecutionClient aiExecutionClient;
    private final WfInstanceMapper instanceMapper;
    private final WfDefinitionMapper definitionMapper;

    /**
     * 构造默认远程 AI 执行适配器。
     *
     * @param aiExecutionClient 工作流 AI 执行内部客户端契约
     * @param instanceMapper    流程实例 Mapper（用于解析发起人与发起组织）
     * @param definitionMapper  流程定义 Mapper（用于解析配置的 AI 成本归属组织）
     */
    public RemoteAgentRuntimeAiInvoker(
            WorkflowAiExecutionClient aiExecutionClient,
            WfInstanceMapper instanceMapper,
            WfDefinitionMapper definitionMapper
    ) {
        this.aiExecutionClient = aiExecutionClient;
        this.instanceMapper = instanceMapper;
        this.definitionMapper = definitionMapper;
    }

    /** 将工作流 SPI 命令转换为内部契约请求并委托远程 AI 执行引擎同步执行（自动透传实例启动时冻结的发布包版本与模型快照）。 */
    @Override
    public WorkflowAiResult invoke(WorkflowAiCommand cmd) {
        CostAttribution attribution = resolveCostAttribution(cmd.instanceId());
        UUID effectivePromptVersionId = cmd.promptVersionId() != null
                ? cmd.promptVersionId()
                : attribution.frozenPromptVersionId();
        UUID effectiveAgentAppId = cmd.agentAppId() != null
                ? cmd.agentAppId()
                : attribution.frozenAgentAppId();
        WorkflowAiInvokeRequest req = new WorkflowAiInvokeRequest(
                WorkflowAiInvokeMode.parseOrDefault(cmd.mode()),
                cmd.tenantId(),
                CALLER_WORKFLOW,
                cmd.instanceId(),
                effectiveAgentAppId,
                cmd.agentAppCode(),
                cmd.promptCode(),
                effectivePromptVersionId,
                cmd.skillName(),
                cmd.systemPrompt(),
                cmd.userPrompt(),
                cmd.variables(),
                cmd.modelDefinitionId(),
                cmd.kbIds(),
                cmd.toolCodes(),
                cmd.enableTools(),
                cmd.outputJson(),
                attribution.costOrgId(),
                attribution.bizName(),
                attribution.starterId(),
                attribution.starterName(),
                attribution.releaseBundleId(),
                attribution.agentAppVersionId(),
                attribution.modelSnapshotId()
        );
        R<WorkflowAiInvokeResponse> resp = aiExecutionClient.invoke(req);
        if (resp == null || resp.code() != 0 || resp.data() == null) {
            String msg = resp != null && resp.message() != null ? resp.message() : "AI 能力服务未返回有效响应";
            throw new IllegalStateException("工作流调用 AI 能力失败：" + msg);
        }
        WorkflowAiInvokeResponse data = resp.data();
        Map<String, Object> tokenUsage = new LinkedHashMap<>();
        tokenUsage.put("promptTokens", data.promptTokens());
        tokenUsage.put("completionTokens", data.completionTokens());
        tokenUsage.put("cachedTokens", data.cachedTokens());
        tokenUsage.put("totalTokens", data.totalTokens());

        // 优先使用运行时实际解析并执行的 Agent 身份（如发布包冻结了 Agent A，而节点配置了 Agent B 编码时，权威来源为 A）
        UUID resolvedAgentId = data.resolvedAgentAppId() != null ? data.resolvedAgentAppId() : effectiveAgentAppId;
        String resolvedAgentCode = (data.resolvedAgentAppCode() != null && !data.resolvedAgentAppCode().isBlank())
                ? data.resolvedAgentAppCode().trim()
                : (effectiveAgentAppId != null ? "" : cmd.agentAppCode());
        UUID resolvedAgentVersionId = data.resolvedAgentAppVersionId() != null
                ? data.resolvedAgentAppVersionId()
                : attribution.agentAppVersionId();

        return new WorkflowAiResult(
                data.runId(),
                data.modelName(),
                data.promptVersion(),
                data.content(),
                data.structuredData(),
                toCitationMaps(data.citations()),
                toToolCallMaps(data.toolCalls()),
                tokenUsage,
                data.estimatedCost(),
                resolvedAgentId,
                resolvedAgentCode,
                resolvedAgentVersionId
        );
    }

    /**
     * 将引用 DTO 列表转为可写入流程上下文的通用 Map 列表。
     *
     * @param citations 原始 AI 引用列表
     * @return 转换后的引用 Map 列表
     */
    private List<Map<String, Object>> toCitationMaps(List<WorkflowAiCitation> citations) {
        if (citations == null || citations.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> list = new ArrayList<>(citations.size());
        for (WorkflowAiCitation item : citations) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("title", item.title());
            m.put("source", item.urlOrFileName());
            m.put("snippet", item.snippet());
            m.put("score", item.score());
            list.add(m);
        }
        return list;
    }

    /**
     * 将工具调用记录转为可写入流程上下文的通用 Map 列表。
     *
     * @param toolCalls 原始 AI 工具调用记录列表
     * @return 转换后的工具调用 Map 列表
     */
    private List<Map<String, Object>> toToolCallMaps(List<WorkflowAiToolCall> toolCalls) {
        if (toolCalls == null || toolCalls.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> list = new ArrayList<>(toolCalls.size());
        for (WorkflowAiToolCall rec : toolCalls) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("toolName", rec.toolName());
            m.put("success", rec.success());
            m.put("durationMs", rec.durationMs());
            m.put("summary", rec.summary());
            list.add(m);
        }
        return list;
    }

    /**
     * 工作流 AI 调用的成本归属与实例启动时冻结依赖快照。
     *
     * @param costOrgId             AI 成本归属组织 ID
     * @param bizName               业务流程名称摘要
     * @param starterId             流程发起人 ID
     * @param starterName           流程发起人姓名
     * @param releaseBundleId       冻结的发布包 ID
     * @param frozenAgentAppId      冻结的 Agent 应用 ID
     * @param agentAppVersionId     冻结的 Agent 应用版本 ID
     * @param modelSnapshotId       冻结的模型快照 ID
     * @param frozenPromptVersionId 冻结的提示词版本 ID
     */
    private record CostAttribution(
            UUID costOrgId,
            String bizName,
            String starterId,
            String starterName,
            UUID releaseBundleId,
            UUID frozenAgentAppId,
            UUID agentAppVersionId,
            UUID modelSnapshotId,
            UUID frozenPromptVersionId
    ) {
        static final CostAttribution EMPTY = new CostAttribution(null, "", null, null, null, null, null, null, null);
    }

    /**
     * 解析工作流实例的 AI 成本归属与启动时冻结的发布依赖快照（Wave 1 G3）：
     * 优先取流程定义配置的 {@code cost_org_id}，并读取 {@code frozen_dependencies} 中的
     * {@code bundleId} / {@code agentAppVersionId} / {@code modelSnapshotId} / {@code promptVersionId}。
     *
     * @param instanceIdStr 流程实例 ID 字符串
     * @return 成本归属与冻结依赖快照，解析失败或缺失时返回 {@link CostAttribution#EMPTY}
     */
    private CostAttribution resolveCostAttribution(String instanceIdStr) {
        if (instanceIdStr == null || instanceIdStr.isBlank() || instanceMapper == null) {
            return CostAttribution.EMPTY;
        }
        try {
            UUID instanceId = UUID.fromString(instanceIdStr.trim());
            WfInstanceEntity instance = instanceMapper.selectById(instanceId);
            if (instance == null) {
                return CostAttribution.EMPTY;
            }
            UUID costOrgId = instance.getOrgId();
            if (definitionMapper != null && instance.getDefinitionId() != null) {
                WfDefinitionEntity def = definitionMapper.selectById(instance.getDefinitionId());
                if (def != null && def.getCostOrgId() != null) {
                    costOrgId = def.getCostOrgId();
                }
            }
            String bizName = (instance.getFlowName() != null ? instance.getFlowName() : "")
                    + (instance.getTitle() != null && !instance.getTitle().isBlank() ? " - " + instance.getTitle() : "");
            Map<String, Object> frozen = parseFrozenDependencies(instance.getFrozenDependencies());
            UUID releaseBundleId = parseUuid(frozen.get("releaseBundleId"));
            if (releaseBundleId == null) {
                releaseBundleId = parseUuid(frozen.get("bundleId"));
            }
            UUID frozenAgentAppId = parseUuid(frozen.get("agentAppId"));
            UUID agentAppVersionId = parseUuid(frozen.get("agentAppVersionId"));
            UUID modelSnapshotId = parseUuid(frozen.get("modelSnapshotId"));
            UUID frozenPromptVersionId = parseUuid(frozen.get("promptVersionId"));
            return new CostAttribution(
                    costOrgId,
                    bizName.trim(),
                    instance.getStarterId(),
                    instance.getStarterName(),
                    releaseBundleId,
                    frozenAgentAppId,
                    agentAppVersionId,
                    modelSnapshotId,
                    frozenPromptVersionId
            );
        } catch (Exception ex) {
            log.warn("解析工作流实例 AI 成本归属与冻结依赖失败: instanceId={}, error={}", instanceIdStr, ex.getMessage());
            return CostAttribution.EMPTY;
        }
    }

    /**
     * 解析流程实例冻结依赖快照 JSON 为键值映射。
     *
     * @param json 冻结依赖 JSON 字符串
     * @return 依赖字段映射，空或解析失败时返回空 Map
     */
    private Map<String, Object> parseFrozenDependencies(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, Object> parsed = JSON_MAPPER.readValue(json, new TypeReference<Map<String, Object>>() {});
            return parsed != null ? parsed : Map.of();
        } catch (Exception ex) {
            return Map.of();
        }
    }

    /**
     * 安全解析 UUID 对象，非法或为空时返回 null。
     *
     * @param raw 原始对象
     * @return UUID 或 null
     */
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
}
