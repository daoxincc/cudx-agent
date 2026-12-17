package com.cudx.cloud.workflow.engine.executor;

import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.workflow.engine.NodeExecutionContext;
import com.cudx.cloud.workflow.engine.NodeExecutionResult;
import com.cudx.cloud.workflow.engine.NodeExecutor;
import com.cudx.cloud.workflow.engine.TemplateExpressionResolver;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 条件分支网关执行器：按配置顺序评估条件分支并路由至首个命中的下游句柄，未命中时走默认分支。
 */
@Slf4j
@Component
public class ConditionNodeExecutor implements NodeExecutor {

    private final TemplateExpressionResolver expressionResolver;

    public ConditionNodeExecutor(TemplateExpressionResolver expressionResolver) {
        this.expressionResolver = expressionResolver;
    }

    @Override
    public WorkflowNodeType supportedType() {
        return WorkflowNodeType.CONDITION;
    }

    @Override
    @SuppressWarnings("unchecked")
    public NodeExecutionResult execute(NodeExecutionContext context) {
        Map<String, Object> config = context.node().safeConfig();
        Object rawBranches = config.get("branches");
        if (!(rawBranches instanceof List<?> branchList) || branchList.isEmpty()) {
            return NodeExecutionResult.continueWith(Map.of("matchedBranch", "", "reason", "no branches configured"));
        }

        String defaultBranchId = null;
        String defaultBranchLabel = "默认分支";
        for (Object item : branchList) {
            if (!(item instanceof Map<?, ?> rawMap)) {
                continue;
            }
            Map<String, Object> branch = (Map<String, Object>) rawMap;
            String branchId = stringVal(branch.get("id"));
            String branchLabel = stringVal(branch.get("label"));
            boolean isDefault = Boolean.TRUE.equals(branch.get("isDefault"));
            if (isDefault) {
                defaultBranchId = branchId;
                defaultBranchLabel = branchLabel.isBlank() ? "默认分支" : branchLabel;
                continue;
            }
            String expression = stringVal(branch.get("expression"));
            String operator = stringVal(branch.get("operator")).toUpperCase();
            String expected = stringVal(branch.get("value"));
            Object actual = expressionResolver.resolvePath(expression, context.variables());
            if (evaluate(actual, operator, expected)) {
                Map<String, Object> output = new LinkedHashMap<>();
                output.put("matchedBranchId", branchId);
                output.put("matchedBranchLabel", branchLabel);
                output.put("expression", expression);
                output.put("actualValue", actual);
                output.put("operator", operator);
                output.put("expectedValue", expected);
                return NodeExecutionResult.continueBranch(branchId, output);
            }
        }

        if (defaultBranchId != null && !defaultBranchId.isBlank()) {
            Map<String, Object> output = new LinkedHashMap<>();
            output.put("matchedBranchId", defaultBranchId);
            output.put("matchedBranchLabel", defaultBranchLabel);
            output.put("isDefault", true);
            return NodeExecutionResult.continueBranch(defaultBranchId, output);
        }

        throw new IllegalStateException("条件分支节点[" + context.node().label() + "]未命中任何分支且未配置默认分支");
    }

    private boolean evaluate(Object actual, String operator, String expected) {
        if ("NOT_EMPTY".equals(operator)) {
            return actual != null && !String.valueOf(actual).isBlank();
        }
        if ("EMPTY".equals(operator)) {
            return actual == null || String.valueOf(actual).isBlank();
        }
        if (actual == null) {
            return "NE".equals(operator) && !expected.isEmpty();
        }
        String actualStr = String.valueOf(actual).trim();
        return switch (operator) {
            case "EQ", "==" -> actualStr.equalsIgnoreCase(expected);
            case "NE", "!=" -> !actualStr.equalsIgnoreCase(expected);
            case "CONTAINS" -> actualStr.toLowerCase().contains(expected.toLowerCase());
            case "GT", ">" -> compareNumeric(actualStr, expected) > 0;
            case "GTE", ">=" -> compareNumeric(actualStr, expected) >= 0;
            case "LT", "<" -> compareNumeric(actualStr, expected) < 0;
            case "LTE", "<=" -> compareNumeric(actualStr, expected) <= 0;
            default -> actualStr.equalsIgnoreCase(expected);
        };
    }

    private int compareNumeric(String left, String right) {
        try {
            return new BigDecimal(left).compareTo(new BigDecimal(right));
        } catch (NumberFormatException ex) {
            log.debug("Fallback to lexical comparison for '{}' vs '{}': {}", left, right, ex.getMessage());
            return left.compareTo(right);
        }
    }

    private String stringVal(Object value) {
        return value != null ? String.valueOf(value).trim() : "";
    }
}
