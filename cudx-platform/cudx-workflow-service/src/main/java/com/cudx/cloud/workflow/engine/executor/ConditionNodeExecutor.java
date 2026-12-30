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
        // 按配置顺序逐条评估非默认条件分支，命中首条即短路路由；默认分支延后作为兜底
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

    /**
     * 按比较运算符评估变量实际值与期望值是否满足条件。
     *
     * @param actual   表达式解析得到的实际值
     * @param operator 比较运算符（如 EQ、NE、GT、CONTAINS、EMPTY 等）
     * @param expected 配置的期望值文本
     * @return 条件是否成立
     */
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

    /**
     * 优先按 BigDecimal 精确数值比较，无法解析为数字时降级为字典序比较。
     *
     * @param left  左操作数文本
     * @param right 右操作数文本
     * @return 比较结果（负数/零/正数）
     */
    private int compareNumeric(String left, String right) {
        try {
            return new BigDecimal(left).compareTo(new BigDecimal(right));
        } catch (NumberFormatException ex) {
            log.debug("数值比较解析失败，降级为字典序比较: left={}, right={}, error={}", left, right, ex.getMessage());
            return left.compareTo(right);
        }
    }

    /**
     * 将对象安全转换为去首尾空白的字符串，null 时返回空串。
     *
     * @param value 原始对象
     * @return 去空白字符串
     */
    private String stringVal(Object value) {
        return value != null ? String.valueOf(value).trim() : "";
    }
}
