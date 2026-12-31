package com.cudx.cloud.workflow.engine.executor;

import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.workflow.engine.NodeExecutionContext;
import com.cudx.cloud.workflow.engine.NodeExecutionResult;
import com.cudx.cloud.workflow.engine.NodeExecutor;
import com.cudx.cloud.workflow.engine.TemplateExpressionResolver;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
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
            String operator = stringVal(branch.get("operator")).toUpperCase(Locale.ROOT);
            String expected = stringVal(branch.get("value"));
            if (expression.isBlank()) {
                log.warn("条件分支节点[{}]的分支[{}]缺少变量路径，按不匹配跳过", context.node().id(), branchId);
                continue;
            }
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
     * 按比较运算符评估变量实际值与期望值是否满足条件（严格区分空值、集合、数值与文本语义）。
     *
     * @param actual   表达式解析得到的实际值
     * @param operator 比较运算符（如 EQ、NE、GT、CONTAINS、EMPTY 等）
     * @param expected 配置的期望值文本
     * @return 条件是否成立
     */
    private boolean evaluate(Object actual, String operator, String expected) {
        if ("NOT_EMPTY".equals(operator)) {
            return !isEmptyValue(actual);
        }
        if ("EMPTY".equals(operator)) {
            return isEmptyValue(actual);
        }
        if (isEmptyValue(actual)) {
            if ("EQ".equals(operator) || "==".equals(operator)) {
                return expected.isEmpty();
            }
            if ("NE".equals(operator) || "!=".equals(operator)) {
                return !expected.isEmpty();
            }
            return false;
        }
        return switch (operator) {
            case "EQ", "==" -> isEqual(actual, expected);
            case "NE", "!=" -> !isEqual(actual, expected);
            case "CONTAINS" -> evaluateContains(actual, expected);
            case "GT", ">" -> compareOrdered(actual, expected, 1);
            case "GTE", ">=" -> compareOrdered(actual, expected, 0) || compareOrdered(actual, expected, 1);
            case "LT", "<" -> compareOrdered(actual, expected, -1);
            case "LTE", "<=" -> compareOrdered(actual, expected, 0) || compareOrdered(actual, expected, -1);
            default -> isEqual(actual, expected);
        };
    }

    /**
     * 判断变量值是否为空（与表单校验口径一致：null、空白串、空集合、空 Map 为空；数值 0 与布尔 false 非空）。
     *
     * @param value 待判断值
     * @return 为空返回 {@code true}
     */
    private boolean isEmptyValue(Object value) {
        if (value == null) {
            return true;
        }
        if (value instanceof CharSequence seq) {
            return seq.toString().trim().isEmpty();
        }
        if (value instanceof Collection<?> col) {
            return col.isEmpty();
        }
        if (value instanceof Map<?, ?> map) {
            return map.isEmpty();
        }
        return false;
    }

    /**
     * 语义相等判断：仅当实际值为 {@link Number} 且目标可解析为有限十进制数时按 {@link BigDecimal#compareTo} 比较，
     * 避免小数尾零或科学计数法影响相等性，同时保证文本编号（如 {@code "001"} 与 {@code "1"}）仍按字符串比较。
     *
     * @param actual   实际变量值
     * @param expected 期望文本值
     * @return 相等返回 {@code true}
     */
    private boolean isEqual(Object actual, String expected) {
        if (actual instanceof Number number) {
            BigDecimal actualDec = toBigDecimalOrNull(number);
            BigDecimal expectedDec = parseBigDecimalSafe(expected);
            if (actualDec != null && expectedDec != null) {
                return actualDec.compareTo(expectedDec) == 0;
            }
        }
        return String.valueOf(actual).trim().equalsIgnoreCase(expected);
    }

    /**
     * 评估包含关系：集合按成员精确匹配（避免 {@code ["AA"]} 误命中 {@code "A"}），文本保留子串匹配。
     * 针对已发布的存量空比较值配置，统一按不匹配返回 {@code false}，防止空子串命中所有非空文本而截断后续分支。
     *
     * @param actual   实际变量值
     * @param expected 期望成员或子串
     * @return 满足包含关系返回 {@code true}
     */
    private boolean evaluateContains(Object actual, String expected) {
        if (expected.isEmpty()) {
            log.warn("条件分支 CONTAINS 运算符缺少比较值，已按不匹配跳过");
            return false;
        }
        if (actual instanceof Collection<?> col) {
            for (Object item : col) {
                if (item != null && isEqual(item, expected)) {
                    return true;
                }
            }
            return false;
        }
        if (actual instanceof Map<?, ?>) {
            return false;
        }
        return String.valueOf(actual).trim().toLowerCase(Locale.ROOT)
                .contains(expected.toLowerCase(Locale.ROOT));
    }

    /**
     * 执行有序大小比较：
     * <ul>
     *     <li>集合/Map 不参与大小比较，直接返回 {@code false}；</li>
     *     <li>若右值为有效数字，则要求左值也必须可解析为有限十进制数并使用 {@link BigDecimal#compareTo}，绝不降级字典序；</li>
     *     <li>仅当左右均为非空纯文本（如 ISO 日期字符串）时，按字典序比较。</li>
     * </ul>
     *
     * @param actual       实际变量值
     * @param expected     期望文本值
     * @param expectedSign 期望符号（-1 表示小于，0 表示等于，1 表示大于）
     * @return 比较结果是否匹配期望符号
     */
    private boolean compareOrdered(Object actual, String expected, int expectedSign) {
        if (actual instanceof Collection<?> || actual instanceof Map<?, ?> || expected.isEmpty()) {
            return false;
        }
        BigDecimal rightDec = parseBigDecimalSafe(expected);
        BigDecimal leftDec = actual instanceof Number number
                ? toBigDecimalOrNull(number)
                : parseBigDecimalSafe(String.valueOf(actual).trim());
        if (leftDec != null && rightDec != null) {
            return Integer.signum(leftDec.compareTo(rightDec)) == expectedSign;
        }
        if (rightDec != null || actual instanceof Number) {
            return false;
        }
        String leftStr = String.valueOf(actual).trim();
        return Integer.signum(leftStr.compareTo(expected)) == expectedSign;
    }

    /**
     * 将任意有限 {@link Number} 转换为 {@link BigDecimal}。
     *
     * @param number 数值对象
     * @return 有限十进制数值，非有限返回 {@code null}
     */
    private BigDecimal toBigDecimalOrNull(Number number) {
        if (number == null) {
            return null;
        }
        if (number instanceof BigDecimal bd) {
            return Double.isFinite(bd.doubleValue()) ? bd : null;
        }
        if (number instanceof BigInteger bi) {
            BigDecimal bd = new BigDecimal(bi);
            return Double.isFinite(bd.doubleValue()) ? bd : null;
        }
        if (number instanceof Byte || number instanceof Short || number instanceof Integer || number instanceof Long) {
            return BigDecimal.valueOf(number.longValue());
        }
        double d = number.doubleValue();
        return Double.isFinite(d) ? BigDecimal.valueOf(d) : null;
    }

    /**
     * 安全解析有限十进制数字文本，非法格式或非有限值返回 {@code null}。
     *
     * @param raw 原始文本
     * @return 有限十进制数值或 {@code null}
     */
    private BigDecimal parseBigDecimalSafe(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        try {
            double d = Double.parseDouble(trimmed);
            if (!Double.isFinite(d)) {
                return null;
            }
            return new BigDecimal(trimmed);
        } catch (NumberFormatException ex) {
            return null;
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
