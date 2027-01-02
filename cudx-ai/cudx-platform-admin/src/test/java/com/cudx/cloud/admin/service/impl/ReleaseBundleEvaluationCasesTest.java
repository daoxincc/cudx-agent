package com.cudx.cloud.admin.service.impl;

import com.cudx.cloud.admin.entity.ReleaseCandidateBundleEntity;
import com.cudx.cloud.admin.enums.PlatformAdminErrorCode;
import com.cudx.cloud.admin.service.impl.ReleaseBundleEvaluationCases.ResolvedEvalCase;
import com.cudx.cloud.admin.service.impl.ReleaseBundleGateService.CreateBundleCommand;
import com.cudx.cloud.admin.service.impl.ReleaseBundleGateService.EvalCaseInput;
import com.cudx.cloud.admin.service.impl.ReleaseBundleGateService.ExecuteEvalCommand;
import com.cudx.cloud.api.admin.dto.AgentAppRuntimeConfig;
import com.cudx.cloud.api.workflow.ai.WorkflowAiNodeContractDTO;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 校验候选包冻结条件与各节点实际参与评测的用例。 */
class ReleaseBundleEvaluationCasesTest {
    private final ReleaseBundleEvaluationCases cases = new ReleaseBundleEvaluationCases();
    private final ReleaseCandidateBundleEntity bundle = new ReleaseCandidateBundleEntity();
    private final UUID app = UUID.randomUUID();
    private final UUID workflow = UUID.randomUUID();
    private final ResolvedEvalCase general = new ResolvedEvalCase(new EvalCaseInput("g", "input", "OK"), false);
    private final ReleaseBundleGateService gate = new ReleaseBundleGateService(null, null, null, null, null, null, "test");

    /** 构建已绑定应用和工作流的候选包。 */
    @BeforeEach
    void setUp() {
        bundle.setAgentAppId(app);
        bundle.setWorkflowDefinitionId(workflow);
        bundle.setWorkflowVersion(1);
        bundle.setTenantId("team");
    }

    /**
     * 核对具体业务错误，避免其他异常被误认为校验成功。
     * @param error 预期错误
     * @param action 待验证操作
     */
    private void rejects(PlatformAdminErrorCode error, Executable action) {
        assertEquals(error.messageCode(), assertThrows(BusinessException.class, action).getMessageCode());
    }

    /** 不允许手工用例缺少输入或期望值，也不能用空集合绕过最少用例数。 */
    @Test
    void rejectsIncompleteCases() {
        for (EvalCaseInput input : Arrays.asList(null, new EvalCaseInput("x", null, "OK"),
                new EvalCaseInput("x", " ", "OK"), new EvalCaseInput("x", "q", null),
                new EvalCaseInput("x", "q", " "))) {
            var command = new ExecuteEvalCommand(Collections.singletonList(input), 1);
            rejects(PlatformAdminErrorCode.BUNDLE_EVAL_CASE_FIELDS_REQUIRED,
                    () -> cases.resolveEffectiveEvalCases("custom", command));
        }
        rejects(PlatformAdminErrorCode.BUNDLE_EVAL_MIN_CASES_REQUIRED,
                () -> cases.resolveEffectiveEvalCases(null, null));
        rejects(PlatformAdminErrorCode.BUNDLE_EVAL_MIN_CASES_REQUIRED,
                () -> cases.resolveEffectiveEvalCases("custom", new ExecuteEvalCommand(null, 1)));
    }

    /** 请求方不能替换托管标准用例，额外用例仍保留其来源。 */
    @Test
    void preservesManagedAssertions() {
        var duplicate = new EvalCaseInput("pilot-std-1", "other", "OTHER");
        var command = new ExecuteEvalCommand(List.of(duplicate, general.input()), 1);
        var result = cases.resolveEffectiveEvalCases(" pilot_order_change ", command);
        assertEquals(4, result.size());
        assertTrue(result.getFirst().managed());
        assertEquals("APPROVED_OK", result.getFirst().input().expectedKeyword());
        assertFalse(result.getLast().managed());
        assertEquals(general, result.getLast());
    }

    /** 契约客户端的空响应、失败响应和异常必须中止评测。 */
    @Test
    void contractFailuresStopEvaluation() {
        cases.setWorkflowInternalClient((id, version, tenant) -> null);
        rejects(PlatformAdminErrorCode.BUNDLE_WORKFLOW_CONTRACT_LOAD_FAILED, this::apply);
        cases.setWorkflowInternalClient((id, version, tenant) -> R.fail(503, "offline"));
        rejects(PlatformAdminErrorCode.BUNDLE_WORKFLOW_CONTRACT_LOAD_FAILED, this::apply);
        cases.setWorkflowInternalClient((id, version, tenant) -> R.ok(null));
        rejects(PlatformAdminErrorCode.BUNDLE_WORKFLOW_CONTRACT_LOAD_FAILED, this::apply);
        cases.setWorkflowInternalClient((id, version, tenant) -> { throw new IllegalStateException("offline"); });
        rejects(PlatformAdminErrorCode.BUNDLE_WORKFLOW_CONTRACT_UNAVAILABLE, this::apply);
    }

    /** 应用契约到通用测试输入。 */
    private void apply() {
        cases.applyWorkflowNodeContracts(bundle, null, List.of(general));
    }

    /** 非空工作流没有 AI 节点时保留原始断言。 */
    @Test
    void emptyContractRetainsOriginalCases() {
        var requested = List.of(general);
        cases.setWorkflowInternalClient((id, version, tenant) -> {
            assertEquals(workflow, id);
            assertEquals(1, version);
            assertEquals("team", tenant);
            return R.ok(List.of());
        });
        assertEquals(requested, cases.applyWorkflowNodeContracts(bundle, null, requested));
    }

    /** 未绑定应用和绑定其他应用均应拒绝。 */
    @Test
    void rejectsUnboundOrMismatchedApplications() {
        var empty = new WorkflowAiNodeContractDTO("n", "N", null, " ", false, false, false, List.of(), null);
        cases.setWorkflowInternalClient((id, version, tenant) -> R.ok(List.of(empty)));
        rejects(PlatformAdminErrorCode.BUNDLE_NODE_AGENT_UNCONFIGURED, this::apply);
        var other = new WorkflowAiNodeContractDTO("n", "N", UUID.randomUUID(), null, false, false, false, null, null);
        cases.setWorkflowInternalClient((id, version, tenant) -> R.ok(List.of(other)));
        rejects(PlatformAdminErrorCode.BUNDLE_NODE_AGENT_ID_MISMATCH, this::apply);
        var byCode = new WorkflowAiNodeContractDTO("n", "N", null, "code", false, false, false, null, null);
        cases.setWorkflowInternalClient((id, version, tenant) -> R.ok(List.of(byCode)));
        var frozen = mock(AgentAppRuntimeConfig.class);
        when(frozen.appCode()).thenReturn("other");
        rejects(PlatformAdminErrorCode.BUNDLE_NODE_AGENT_CODE_MISMATCH,
                () -> cases.applyWorkflowNodeContracts(bundle, frozen, List.of(general)));
        when(frozen.appCode()).thenReturn(" CODE ");
        assertSame(byCode, cases.applyWorkflowNodeContracts(bundle, frozen, List.of(general))
                .getFirst().input().boundWorkflowNode());
    }

    /** 普通节点使用专属用例，受控节点保留通用断言并合并字段。 */
    @Test
    void keepsControlledRequirementsAndRoutesDedicatedCases() {
        var controlled = new WorkflowAiNodeContractDTO("a", "A", app, null, true, false, false,
                Arrays.asList(null, " ", " status ", "action"), null);
        var ordinary = new WorkflowAiNodeContractDTO("b", "B", app, "", false, false, false, null, null);
        cases.setWorkflowInternalClient((id, version, tenant) -> R.ok(List.of(controlled, ordinary)));
        var managed = new ResolvedEvalCase(new EvalCaseInput("m", "q", "OK", Map.of(), false,
                Arrays.asList(null, "", "status")), true);
        var dedicated = new ResolvedEvalCase(new EvalCaseInput("d", "q", "result", Map.of(), false,
                List.of(), null, " b "), false);
        var result = cases.applyWorkflowNodeContracts(bundle, null, List.of(managed, dedicated));
        assertEquals(2, result.size());
        var first = result.getFirst().input();
        assertEquals("a::m", first.caseId());
        assertTrue(first.requireJson());
        assertEquals(List.of("status", "action"), first.requiredFields());
        assertEquals("OK", first.expectedKeyword());
        var second = result.getLast().input();
        assertEquals("b::d", second.caseId());
        assertFalse(second.requireJson());
        assertEquals("result", second.expectedKeyword());
        rejects(PlatformAdminErrorCode.BUNDLE_NODE_NO_EVAL_CASES,
                () -> cases.applyWorkflowNodeContracts(bundle, null, List.of(dedicated)));
        cases.setWorkflowInternalClient((id, version, tenant) -> R.ok(List.of(controlled)));
        rejects(PlatformAdminErrorCode.BUNDLE_EVAL_TARGET_NODE_NOT_FOUND,
                () -> cases.applyWorkflowNodeContracts(bundle, null, List.of(dedicated)));
    }

    /**
     * 试点编码必填。
     * @param code 缺失或空白的编码
     */
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = " ")
    void pilotRequired(String code) {
        var command = new CreateBundleCommand("team", code, app, app, workflow, 1, null, null, null);
        rejects(PlatformAdminErrorCode.BUNDLE_PILOT_CODE_REQUIRED, () -> gate.createCandidateBundle(command, "op"));
    }

    /** 创建和读取候选包均需完整的冻结指针。 */
    @Test
    void missingFrozenVersionsStopBeforePersistence() {
        rejects(PlatformAdminErrorCode.BUNDLE_PILOT_CODE_REQUIRED, () -> gate.createCandidateBundle(null, "op"));
        rejects(PlatformAdminErrorCode.BUNDLE_MISSING_FROZEN_AGENT, () -> gate.assertRequiredFrozenVersionsPresent(bundle));
        for (UUID agent : new UUID[]{null, app}) {
            var command = new CreateBundleCommand("team", "p", agent, null, workflow, 1, null, null, null);
            rejects(PlatformAdminErrorCode.BUNDLE_AGENT_FROZEN_REQUIRED, () -> gate.createCandidateBundle(command, "op"));
        }
        bundle.setAgentAppVersionId(UUID.randomUUID());
        for (Integer version : new Integer[]{null, 0, -1}) {
            bundle.setWorkflowVersion(version);
            rejects(PlatformAdminErrorCode.BUNDLE_MISSING_FROZEN_WORKFLOW,
                    () -> gate.assertRequiredFrozenVersionsPresent(bundle));
            var command = new CreateBundleCommand("team", "p", app, app, workflow, version, null, null, null);
            rejects(PlatformAdminErrorCode.BUNDLE_WORKFLOW_FROZEN_REQUIRED, () -> gate.createCandidateBundle(command, "op"));
        }
        bundle.setWorkflowVersion(1);
        rejects(PlatformAdminErrorCode.BUNDLE_MISSING_FROZEN_MODEL_SNAPSHOT,
                () -> gate.assertRequiredFrozenVersionsPresent(bundle));
        var command = new CreateBundleCommand("team", "p", app, app, workflow, 1, null, null, null);
        rejects(PlatformAdminErrorCode.BUNDLE_MODEL_REQUIRED, () -> gate.createCandidateBundle(command, "op"));
    }

    /** 缺失客户端时不能把绑定工作流的发布包降级为通用评测。 */
    @Test
    void missingClientStopsEvaluation() {
        rejects(PlatformAdminErrorCode.BUNDLE_WORKFLOW_CONTRACT_UNAVAILABLE, this::apply);
    }

    /** 节点契约为空时，不能忽略用例明确指定的目标节点。 */
    @Test
    void emptyContractRejectsDedicatedCase() {
        cases.setWorkflowInternalClient((id, version, tenant) -> R.ok(List.of()));
        var dedicated = new ResolvedEvalCase(EvalCaseInput.forNode("gone", "d", "q", "OK"), false);
        rejects(PlatformAdminErrorCode.BUNDLE_EVAL_TARGET_NODE_NOT_FOUND,
                () -> cases.applyWorkflowNodeContracts(bundle, null, List.of(general, dedicated)));
    }

    /** 缺失或重复的节点标识不能参与节点级统计。 */
    @Test
    void malformedNodesStopEvaluation() {
        var valid = new WorkflowAiNodeContractDTO("n", "甲", app, null, false, false, false, List.of(), "");
        var duplicate = new WorkflowAiNodeContractDTO(" n ", "乙", app, null, false, false, false, List.of(), "");
        var blank = new WorkflowAiNodeContractDTO(" ", "丙", app, null, false, false, false, List.of(), "");
        for (var nodes : List.of(Arrays.asList(valid, null), List.of(blank), List.of(valid, duplicate))) {
            cases.setWorkflowInternalClient((id, version, tenant) -> R.ok(nodes));
            rejects(PlatformAdminErrorCode.BUNDLE_WORKFLOW_CONTRACT_LOAD_FAILED, this::apply);
        }
    }

    /** 重复提交同一编号不能凑足最低三条用例，也不能覆盖另一条断言。 */
    @Test
    void duplicateIdentifiersCannotPadSuite() {
        var other = new EvalCaseInput(" g ", "different", "NO");
        var cmd = new ExecuteEvalCommand(List.of(general.input(), other, new EvalCaseInput("b", "q", "OK")), 1);
        var error = assertThrows(BusinessException.class, () -> cases.resolveEffectiveEvalCases("custom", cmd));
        assertEquals("admin.bundle.eval_case_id_invalid", error.getMessageCode());
    }

    /**
     * 手工用例编号缺失时返回业务错误，托管套件不能因后续追加用例触发空指针。
     * @param id 缺失或空白的用例编号
     */
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = " ")
    void invalidCaseIdFailsBeforeMerging(String id) {
        var cmd = new ExecuteEvalCommand(List.of(new EvalCaseInput(id, "q", "OK"), general.input()), 1);
        var error = assertThrows(BusinessException.class, () -> cases.resolveEffectiveEvalCases("pilot_order_change", cmd));
        assertEquals("admin.bundle.eval_case_id_invalid", error.getMessageCode());
    }

    /** 托管编号两端的空白不能产生额外计分项。 */
    @Test
    void trimsManagedIdentifiersBeforeMatching() {
        var cmd = new ExecuteEvalCommand(List.of(new EvalCaseInput(" pilot-std-1 ", "q", "NO")), 1);
        var result = cases.resolveEffectiveEvalCases("pilot_order_change", cmd);
        assertEquals(3, result.size());
        assertTrue(result.stream().allMatch(ResolvedEvalCase::managed));
    }
}
