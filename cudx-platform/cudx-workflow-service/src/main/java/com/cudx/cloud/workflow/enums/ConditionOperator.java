package com.cudx.cloud.workflow.enums;

import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * 条件分支节点支持的标准比较运算符枚举（同时承载历史符号别名映射，作为发布校验与执行器的唯一真相源）。
 */
public enum ConditionOperator {

    /** 相等比较（兼容历史别名 {@code ==}）。 */
    EQ(true, Set.of("EQ", "==")),

    /** 不相等比较（兼容历史别名 {@code !=}）。 */
    NE(true, Set.of("NE", "!=")),

    /** 严格大于比较（兼容历史别名 {@code >}）。 */
    GT(true, Set.of("GT", ">")),

    /** 大于等于比较（兼容历史别名 {@code >=}）。 */
    GTE(true, Set.of("GTE", ">=")),

    /** 严格小于比较（兼容历史别名 {@code <}）。 */
    LT(true, Set.of("LT", "<")),

    /** 小于等于比较（兼容历史别名 {@code <=}）。 */
    LTE(true, Set.of("LTE", "<=")),

    /** 包含比较（集合成员匹配或文本子串包含）。 */
    CONTAINS(true, Set.of("CONTAINS")),

    /** 为空判断（单参数运算符，无需比较值）。 */
    EMPTY(false, Set.of("EMPTY")),

    /** 非空判断（单参数运算符，无需比较值）。 */
    NOT_EMPTY(false, Set.of("NOT_EMPTY"));

    private final boolean requiresComparisonValue;
    private final Set<String> acceptedTokens;

    /**
     * 构造条件运算符枚举项。
     *
     * @param requiresComparisonValue 是否要求非空比较值
     * @param acceptedTokens          该运算符接受的标准名与历史别名集合（均为大写/符号形式）
     */
    ConditionOperator(boolean requiresComparisonValue, Set<String> acceptedTokens) {
        this.requiresComparisonValue = requiresComparisonValue;
        this.acceptedTokens = acceptedTokens;
    }

    /**
     * 返回当前运算符是否需要配置非空比较值。
     *
     * @return 需要比较值返回 {@code true}，单参数运算符（{@code EMPTY}/{@code NOT_EMPTY}）返回 {@code false}
     */
    public boolean requiresComparisonValue() {
        return requiresComparisonValue;
    }

    /**
     * 按严格规则解析原始运算符文本，明确区分“未填写”与“未知值”：
     * <ul>
     *     <li>{@code null} 或空白字符串视为未填写，按兼容默认返回 {@link #EQ}；</li>
     *     <li>匹配标准名或历史别名时返回对应枚举项；</li>
     *     <li>其余非空未知字符串（如 {@code GTEQ}）返回 {@link Optional#empty()}，供调用方拒绝执行或发布。</li>
     * </ul>
     *
     * @param rawOperator 原始运算符配置值
     * @return 解析得到的标准运算符，若为非空未知值则返回 {@link Optional#empty()}
     */
    public static Optional<ConditionOperator> parseOrDefaultWhenBlank(Object rawOperator) {
        if (rawOperator == null) {
            return Optional.of(EQ);
        }
        String normalized = String.valueOf(rawOperator).trim();
        if (normalized.isEmpty()) {
            return Optional.of(EQ);
        }
        String upper = normalized.toUpperCase(Locale.ROOT);
        for (ConditionOperator op : values()) {
            if (op.acceptedTokens.contains(upper)) {
                return Optional.of(op);
            }
        }
        return Optional.empty();
    }
}
