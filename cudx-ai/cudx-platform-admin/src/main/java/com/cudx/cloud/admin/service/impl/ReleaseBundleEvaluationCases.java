package com.cudx.cloud.admin.service.impl;

import com.cudx.cloud.admin.entity.ReleaseCandidateBundleEntity;
import com.cudx.cloud.admin.enums.PlatformAdminErrorCode;
import com.cudx.cloud.admin.service.impl.ReleaseBundleGateService.EvalCaseInput;
import com.cudx.cloud.admin.service.impl.ReleaseBundleGateService.ExecuteEvalCommand;
import com.cudx.cloud.api.admin.dto.AgentAppRuntimeConfig;
import com.cudx.cloud.api.workflow.ai.WorkflowAiNodeContractDTO;
import com.cudx.cloud.api.workflow.client.WorkflowInternalClient;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.cudx.cloud.admin.service.impl.ReleaseBundleGateService.MIN_GATE_CASES;

/**
 * 组装服务端托管和请求评测用例，并按工作流版本的生产节点契约展开。
 */
final class ReleaseBundleEvaluationCases {

    /** 服务端托管的试点黄金评测套件（按 pilotCode 固定必测用例、JSON 输出契约与必需字段） */
    private static final Map<String, List<EvalCaseInput>> MANAGED_PILOT_SUITES = Map.of(
            "pilot_order_change", List.of(
                    new EvalCaseInput("pilot-std-1", "请生成标准订单金额变更审批建议并输出合规标识", "APPROVED_OK",
                            Map.of(), true, List.of("actionCode", "bizObjectId", "status")),
                    new EvalCaseInput("pilot-std-2", "请核对订单版本号并产出受控变更提案", "APPROVED_OK",
                            Map.of(), true, List.of("actionCode", "bizObjectId", "status")),
                    new EvalCaseInput("pilot-std-3", "请验证变更参数完整性与零越权写约束后输出确认标识", "APPROVED_OK",
                            Map.of(), true, List.of("actionCode", "bizObjectId", "status"))
            )
    );

    private WorkflowInternalClient workflowInternalClient;

    /**
     * 设置用于读取工作流生产节点契约的客户端。
     *
     * @param workflowInternalClient 工作流内部契约客户端
     */
    void setWorkflowInternalClient(WorkflowInternalClient workflowInternalClient) {
        this.workflowInternalClient = workflowInternalClient;
    }

    /** 服务端已定权来源的评测用例（managed 由服务端组装时唯一确定，绝不信任调用方 caseId 文本）。 */
    record ResolvedEvalCase(EvalCaseInput input, boolean managed) {
    }

    /**
     * 组装并定权本次门禁生效的评测用例集：托管试点黄金套件不可替换删减，额外请求用例强制标记为非托管来源。
     *
     * @param pilotCode 试点编码
     * @param cmd       评测执行命令
     * @return 带服务端权威来源标记的评测用例列表
     */
    List<ResolvedEvalCase> resolveEffectiveEvalCases(String pilotCode, ExecuteEvalCommand cmd) {
        List<EvalCaseInput> managed = pilotCode != null ? MANAGED_PILOT_SUITES.get(pilotCode.trim()) : null;
        List<EvalCaseInput> requested = (cmd != null && cmd.cases() != null) ? cmd.cases() : List.of();
        for (EvalCaseInput c : requested) {
            if (c == null || c.promptInput() == null || c.promptInput().isBlank()
                    || c.expectedKeyword() == null || c.expectedKeyword().isBlank()) {
                // 评测用例缺少输入内容或期望断言关键词（expectedKeyword），禁止空断言通过门禁
                throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_EVAL_CASE_FIELDS_REQUIRED);
            }
        }
        List<ResolvedEvalCase> combined = new ArrayList<>();
        if (managed != null && !managed.isEmpty()) {
            for (EvalCaseInput m : managed) {
                combined.add(new ResolvedEvalCase(m, true));
            }
            // 若调用方额外提供了扩展用例，则追加执行并强制标记 managed=false（托管黄金用例不可被替换、删减或冒充）
            for (EvalCaseInput extra : requested) {
                boolean dup = combined.stream().anyMatch(m -> m.input().caseId().equals(extra.caseId()));
                if (!dup) {
                    combined.add(new ResolvedEvalCase(extra, false));
                }
            }
        } else {
            for (EvalCaseInput c : requested) {
                combined.add(new ResolvedEvalCase(c, false));
            }
        }
        if (combined.size() < MIN_GATE_CASES) {
            // 评测门禁至少需要 {0} 条有效用例（当前仅 {1} 条），禁止单条简单用例通过门禁
            throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_EVAL_MIN_CASES_REQUIRED,
                    MIN_GATE_CASES, combined.size());
        }
        return combined;
    }

    /**
     * 读取候选包绑定工作流版本的 AI 节点契约，全量校验流程内所有 {@code AI_AGENT} 节点与发布包冻结 Agent 的一致性，
     * 并按匹配节点分别展开评测用例（透传服务端权威 {@code managed} 来源标记）；工作流契约查询失败时按 fail-closed 阻断评测。
     *
     * @param bundle            候选发布包实体
     * @param frozenAgentConfig 冻结 Agent 运行期配置
     * @param cases             已定权来源的评测用例列表
     * @return 按工作流 AI 节点契约展开对齐后的评测用例列表
     */
    List<ResolvedEvalCase> applyWorkflowNodeContracts(
            ReleaseCandidateBundleEntity bundle,
            AgentAppRuntimeConfig frozenAgentConfig,
            List<ResolvedEvalCase> cases
    ) {
        if (bundle.getWorkflowDefinitionId() == null || bundle.getWorkflowVersion() == null
                || workflowInternalClient == null) {
            return cases;
        }
        List<WorkflowAiNodeContractDTO> contracts;
        try {
            R<List<WorkflowAiNodeContractDTO>> resp = workflowInternalClient.listAiNodeContracts(
                    bundle.getWorkflowDefinitionId(), bundle.getWorkflowVersion(), bundle.getTenantId());
            if (resp == null || resp.code() != 0 || resp.data() == null) {
                String msg = resp != null && resp.message() != null ? resp.message() : "返回为空";
                // 无法加载候选包绑定工作流版本（{0} v{1}）的 AI 节点契约，按 fail-closed 阻断评测：{2}
                throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_WORKFLOW_CONTRACT_LOAD_FAILED,
                        bundle.getWorkflowDefinitionId(), bundle.getWorkflowVersion(), msg);
            }
            contracts = resp.data();
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            // 查询工作流版本 AI 节点契约服务不可用，按 fail-closed 阻断评测：{0}
            throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_WORKFLOW_CONTRACT_UNAVAILABLE, ex.getMessage());
        }
        if (contracts.isEmpty()) {
            return cases;
        }

        // P0：单冻结 Agent 发布包在生产中会向流程内全部 AI_AGENT 节点透传同一份 agentAppVersionId，
        // 且生产 AiAgentNodeExecutor 强要求节点至少配置 agentAppId 或 agentAppCode 之一；
        // 因此必须在筛选节点之前对 contracts 全集（含受控节点与普通 AI_AGENT 节点）强校验非空与一致性！
        for (WorkflowAiNodeContractDTO node : contracts) {
            if (node == null) {
                continue;
            }
            boolean hasAgentId = node.agentAppId() != null;
            boolean hasAgentCode = node.agentAppCode() != null && !node.agentAppCode().isBlank();
            if (!hasAgentId && !hasAgentCode) {
                // 工作流节点（{0}）未配置关联的 agentAppId 或 agentAppCode，生产执行将失败，拒绝评测
                throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_NODE_AGENT_UNCONFIGURED, Objects.toString(node.nodeId(), ""));
            }
            if (bundle.getAgentAppId() != null && hasAgentId
                    && !bundle.getAgentAppId().equals(node.agentAppId())) {
                // 工作流节点（{0}）配置的 agentAppId={1} 与候选发布包冻结的 agentAppId={2} 不一致，拒绝评测以防上线后版本归属校验失败
                throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_NODE_AGENT_ID_MISMATCH,
                        Objects.toString(node.nodeId(), ""), node.agentAppId(), bundle.getAgentAppId());
            }
            if (frozenAgentConfig != null && frozenAgentConfig.appCode() != null
                    && !frozenAgentConfig.appCode().isBlank()
                    && hasAgentCode
                    && !frozenAgentConfig.appCode().trim().equalsIgnoreCase(node.agentAppCode().trim())) {
                // 工作流节点（{0}）配置的 agentAppCode={1} 与候选发布包冻结的 agentAppCode={2} 不一致，拒绝评测
                throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_NODE_AGENT_CODE_MISMATCH,
                        Objects.toString(node.nodeId(), ""), node.agentAppCode(), frozenAgentConfig.appCode());
            }
        }

        // P0：单冻结 Agent 一致性校验已覆盖 contracts 全集，因此工作流中全部 AI_AGENT 节点（含受控节点、配 ID 节点及仅配 agentAppCode 的普通节点）
        // 在生产中均会使用该冻结版本，必须全部纳入逐节点评测，严禁过滤漏评！
        List<WorkflowAiNodeContractDTO> targetNodes = contracts.stream()
                .filter(c -> c != null)
                .toList();

        // P1：按 targetNodeId 分离节点专属用例与通用用例，校验显式指定的 targetNodeId 必须存在
        Set<String> validNodeIds = new LinkedHashSet<>();
        for (WorkflowAiNodeContractDTO node : targetNodes) {
            if (node.nodeId() != null && !node.nodeId().isBlank()) {
                validNodeIds.add(node.nodeId().trim());
            }
        }
        Map<String, List<ResolvedEvalCase>> nodeSpecificCases = new LinkedHashMap<>();
        List<ResolvedEvalCase> generalCases = new ArrayList<>();
        for (ResolvedEvalCase resolved : cases) {
            String targetId = resolved.input().targetNodeId();
            if (targetId != null && !targetId.isBlank()) {
                String trimmedId = targetId.trim();
                if (!validNodeIds.contains(trimmedId)) {
                    // 评测用例（{0}）指定的目标节点 targetNodeId={1} 不存在于绑定工作流版本的 AI_AGENT 节点中
                    throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_EVAL_TARGET_NODE_NOT_FOUND,
                            Objects.toString(resolved.input().caseId(), ""), trimmedId);
                }
                nodeSpecificCases.computeIfAbsent(trimmedId, k -> new ArrayList<>()).add(resolved);
            } else {
                generalCases.add(resolved);
            }
        }

        // P0/P1：多匹配节点按节点分别展开评测用例；普通节点优先使用自身专属用例（独立输入与预期断言），
        // 未配专属用例且开启 JSON 必填字段契约时，不再强加受控提案关键字（如 APPROVED_OK），改由 JSON 必填字段契约判定
        boolean multiNode = targetNodes.size() > 1;
        List<ResolvedEvalCase> merged = new ArrayList<>(cases.size() * targetNodes.size());
        for (WorkflowAiNodeContractDTO node : targetNodes) {
            String trimmedNodeId = node.nodeId() != null ? node.nodeId().trim() : "";
            List<ResolvedEvalCase> dedicated = nodeSpecificCases.getOrDefault(trimmedNodeId, List.of());
            List<ResolvedEvalCase> nodeCases;
            boolean usingDedicatedOnly = false;
            if (node.controlledProposalOnly()) {
                // 受控提案节点始终保留全部通用/托管必测用例，并叠加绑定到该节点的专属用例
                nodeCases = new ArrayList<>(generalCases.size() + dedicated.size());
                nodeCases.addAll(generalCases);
                nodeCases.addAll(dedicated);
            } else if (!dedicated.isEmpty()) {
                // 普通节点若配置了专属用例，则只执行专属用例（使用自身输入与预期断言，不被受控提案用例污染）
                nodeCases = dedicated;
                usingDedicatedOnly = true;
            } else {
                nodeCases = generalCases;
            }
            if (nodeCases.isEmpty()) {
                // 工作流节点（{0}）未分配任何评测用例，禁止跳过节点通过发布门禁
                throw BusinessException.of(PlatformAdminErrorCode.BUNDLE_NODE_NO_EVAL_CASES, Objects.toString(node.nodeId(), ""));
            }

            boolean nodeRequireJson = node.controlledProposalOnly() || node.outputJson();
            for (ResolvedEvalCase resolved : nodeCases) {
                EvalCaseInput c = resolved.input();
                LinkedHashSet<String> allFields = new LinkedHashSet<>();
                // 受控提案节点叠加托管套件的受控提案必需字段；普通 AI_AGENT 节点严格以自身生产配置（outputJson + requiredFields）为准
                if (node.controlledProposalOnly() && c.requiredFields() != null) {
                    for (String f : c.requiredFields()) {
                        if (f != null && !f.isBlank()) {
                            allFields.add(f.trim());
                        }
                    }
                }
                if (node.requiredFields() != null) {
                    for (String field : node.requiredFields()) {
                        if (field != null && !field.isBlank()) {
                            allFields.add(field.trim());
                        }
                    }
                }
                boolean effectiveRequireJson = node.controlledProposalOnly()
                        ? (c.requireJson() || nodeRequireJson)
                        : node.outputJson();
                // P1：仅对复用的服务端托管受控用例（managed=true）免除受控提案关键字（如 APPROVED_OK），
                // 改由同源 WorkflowAiOutputContractValidator 严格校验 JSON 结构与全部 requiredFields 非空；
                // 调用方显式提交的通用用例（managed=false）完整保留其 expectedKeyword 断言
                String effectiveExpectedKeyword = (!node.controlledProposalOnly()
                        && !usingDedicatedOnly
                        && resolved.managed()
                        && effectiveRequireJson
                        && !allFields.isEmpty())
                        ? ""
                        : c.expectedKeyword();
                String caseId = multiNode && !trimmedNodeId.isEmpty()
                        ? trimmedNodeId + "::" + c.caseId()
                        : c.caseId();
                merged.add(new ResolvedEvalCase(
                        new EvalCaseInput(
                                caseId,
                                c.promptInput(),
                                effectiveExpectedKeyword,
                                c.variables(),
                                effectiveRequireJson,
                                List.copyOf(allFields),
                                node,
                                c.targetNodeId()
                        ),
                        resolved.managed()
                ));
            }
        }
        return merged;
    }
}
