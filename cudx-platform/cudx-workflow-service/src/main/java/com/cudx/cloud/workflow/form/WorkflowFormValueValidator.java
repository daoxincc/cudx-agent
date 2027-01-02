package com.cudx.cloud.workflow.form;

import com.cudx.cloud.api.workflow.enums.FieldPermission;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import lombok.extern.slf4j.Slf4j;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 工作流表单运行时字段值校验、规范化与语义等价比对器。
 */
@Slf4j
final class WorkflowFormValueValidator {

    /**
     * 校验单个表单字段值是否满足必填、数值范围、小数精度、静态选项、长度及正则表达式约束。
     *
     * @param def               表单字段定义
     * @param perm              当前节点对该字段的有效权限
     * @param val               待校验的字段值
     * @param validatePrecision 是否校验数字小数位数上限（发起或本次主动编辑时为 true，未编辑存量原值为 false）
     */
    void validateFieldValue(FormFieldDef def, FieldPermission perm, Object val, boolean validatePrecision) {
        boolean mustFill = perm == FieldPermission.REQUIRED || def.required();
        boolean empty = isEmptyValue(val);
        if (mustFill && empty) {
            if (def.requiredMessage() != null && !def.requiredMessage().isBlank()) {
                // 自定义必填校验提示：{0}
                throw BusinessException.of(WorkflowErrorCode.FORM_FIELD_CUSTOM_ERROR, def.requiredMessage());
            }
            // 请填写「{0}」
            throw BusinessException.of(WorkflowErrorCode.FORM_FIELD_REQUIRED, def.label());
        }
        if (empty) {
            return;
        }

        if ("NUMBER".equalsIgnoreCase(def.widget())) {
            validateNumberValue(def, val, validatePrecision);
            return;
        }

        if (WorkflowFormSchemaParser.isStaticOptionWidget(def.widget())
                && (def.hasStaticOptionsConfig() || !def.options().isEmpty())) {
            validateStaticOptions(def, val);
            return;
        }

        if (val instanceof CharSequence seq) {
            validateTextValue(def, seq.toString().trim());
        }
    }

    /**
     * 将表单字段值规范化为约定存储类型（数字字段统一归一化为有限数值对象，杜绝非有限值或字符串落库）。
     *
     * @param def 表单字段定义
     * @param val 原始字段值
     * @return 规范化后的字段值
     */
    Object normalizeFieldValue(FormFieldDef def, Object val) {
        if (isEmptyValue(val)) {
            return val;
        }
        if ("NUMBER".equalsIgnoreCase(def.widget())) {
            return normalizeNumber(val, def.label());
        }
        return val;
    }

    /**
     * 判断两个表单字段值在语义上是否等价（用于变更留痕与并发冲突比对）。
     *
     * @param a 第一个字段值
     * @param b 第二个字段值
     * @return 语义等价返回 true，否则返回 false
     */
    boolean isEquivalent(Object a, Object b) {
        if (Objects.equals(a, b)) {
            return true;
        }
        if (isEmptyValue(a) && isEmptyValue(b)) {
            return true;
        }
        if (a instanceof Number n1 && b instanceof Number n2) {
            BigDecimal d1 = toBigDecimalOrNull(n1);
            BigDecimal d2 = toBigDecimalOrNull(n2);
            if (d1 != null && d2 != null) {
                return d1.compareTo(d2) == 0;
            }
            return Double.compare(n1.doubleValue(), n2.doubleValue()) == 0;
        }
        return false;
    }

    /**
     * 校验数值控件字段值的小数精度与上下界范围。
     *
     * @param def               表单字段定义
     * @param val               原始数值字段值
     * @param validatePrecision 是否校验小数位数上限
     */
    private void validateNumberValue(FormFieldDef def, Object val, boolean validatePrecision) {
        BigDecimal num = normalizeNumber(val, def.label());
        if (validatePrecision && def.precision() != null && def.precision() >= 0) {
            int actualScale = Math.max(0, num.stripTrailingZeros().scale());
            if (actualScale > def.precision()) {
                if (def.precision() == 0) {
                    // 「{0}」必须为整数
                    throw BusinessException.of(WorkflowErrorCode.FORM_FIELD_INTEGER_REQUIRED, def.label());
                }
                // 「{0}」最多允许 {1} 位小数
                throw BusinessException.of(
                        WorkflowErrorCode.FORM_FIELD_PRECISION_EXCEEDED,
                        def.label(),
                        def.precision()
                );
            }
        }
        if (def.min() != null && num.compareTo(def.min()) < 0) {
            // 「{0}」不能小于 {1}
            throw BusinessException.of(
                    WorkflowErrorCode.FORM_FIELD_MIN_VALUE,
                    def.label(),
                    def.min().stripTrailingZeros().toPlainString()
            );
        }
        if (def.max() != null && num.compareTo(def.max()) > 0) {
            // 「{0}」不能大于 {1}
            throw BusinessException.of(
                    WorkflowErrorCode.FORM_FIELD_MAX_VALUE,
                    def.label(),
                    def.max().stripTrailingZeros().toPlainString()
            );
        }
    }

    /**
     * 校验文本控件字段值的长度范围与正则表达式约束。
     *
     * @param def 表单字段定义
     * @param str 去除首尾空白后的文本值
     */
    private void validateTextValue(FormFieldDef def, String str) {
        if (def.minLength() != null && str.length() < def.minLength()) {
            // 「{0}」长度不能少于 {1} 个字符
            throw BusinessException.of(WorkflowErrorCode.FORM_FIELD_MIN_LENGTH, def.label(), def.minLength());
        }
        if (def.maxLength() != null && str.length() > def.maxLength()) {
            // 「{0}」长度不能超过 {1} 个字符
            throw BusinessException.of(WorkflowErrorCode.FORM_FIELD_MAX_LENGTH, def.label(), def.maxLength());
        }
        if (def.pattern() != null && !def.pattern().isBlank()) {
            try {
                if (!Pattern.compile(def.pattern()).matcher(str).matches()) {
                    if (def.patternMessage() != null && !def.patternMessage().isBlank()) {
                        // 自定义格式校验提示：{0}
                        throw BusinessException.of(WorkflowErrorCode.FORM_FIELD_CUSTOM_ERROR, def.patternMessage());
                    }
                    // 「{0}」格式不正确
                    throw BusinessException.of(WorkflowErrorCode.FORM_FIELD_PATTERN_INVALID, def.label());
                }
            } catch (PatternSyntaxException ex) {
                log.warn("工作流表单字段正则表达式语法无效: field={}, reason={}", def.field(), ex.getMessage());
            }
        }
    }

    /**
     * 校验静态选项控件（SELECT / RADIO / CHECKBOX）的提交值是否全部属于当前版本声明的选项值集合。
     *
     * @param def 字段定义
     * @param val 非空的待校验字段值
     */
    private void validateStaticOptions(FormFieldDef def, Object val) {
        Set<String> allowed = new LinkedHashSet<>(def.options());
        boolean isMulti = "CHECKBOX".equalsIgnoreCase(def.widget()) || def.multiple();
        if (isMulti) {
            if (!(val instanceof Collection<?> col)) {
                // 「{0}」包含无效选项，请重新选择
                throw BusinessException.of(WorkflowErrorCode.FORM_FIELD_OPTION_INVALID, def.label());
            }
            for (Object item : col) {
                if (item == null || !allowed.contains(String.valueOf(item))) {
                    // 「{0}」包含无效选项，请重新选择
                    throw BusinessException.of(WorkflowErrorCode.FORM_FIELD_OPTION_INVALID, def.label());
                }
            }
            return;
        }
        if (val instanceof Collection<?> || val instanceof Map<?, ?>) {
            // 「{0}」包含无效选项，请重新选择
            throw BusinessException.of(WorkflowErrorCode.FORM_FIELD_OPTION_INVALID, def.label());
        }
        if (!allowed.contains(String.valueOf(val))) {
            // 「{0}」包含无效选项，请重新选择
            throw BusinessException.of(WorkflowErrorCode.FORM_FIELD_OPTION_INVALID, def.label());
        }
    }

    /**
     * 将数字字段值解析并规范化为有限 {@link BigDecimal}，拒绝 {@code NaN}、无穷大、超大指数溢出及非法数字字符串。
     *
     * @param val   原始字段值
     * @param label 字段展示名称（用于报错提示）
     * @return 有限十进制数值对象
     */
    private BigDecimal normalizeNumber(Object val, String label) {
        if (val instanceof Number number) {
            BigDecimal converted = toBigDecimalOrNull(number);
            if (converted == null || !Double.isFinite(converted.doubleValue())) {
                // 「{0}」必须为有效数字
                throw BusinessException.of(WorkflowErrorCode.FORM_FIELD_NUMBER_INVALID, label);
            }
            return converted;
        }
        String trimmed = String.valueOf(val).trim();
        BigDecimal parsed = WorkflowFormSchemaParser.parseBigDecimalSafe(trimmed);
        if (parsed == null) {
            // 「{0}」必须为有效数字
            throw BusinessException.of(WorkflowErrorCode.FORM_FIELD_NUMBER_INVALID, label);
        }
        return parsed;
    }

    /**
     * 将任意有限 {@link Number} 安全转换为 {@link BigDecimal}（非有限浮点返回 {@code null}）。
     *
     * @param number 原始数值对象
     * @return 对应的十进制数值对象，非有限或不支持时返回 null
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
     * 判断表单字段值是否为空（兼容 null、空白字符串、空集合与空 Map）。
     *
     * @param val 待判断的字段值
     * @return 为空返回 true，否则返回 false
     */
    private boolean isEmptyValue(Object val) {
        if (val == null) {
            return true;
        }
        if (val instanceof CharSequence seq) {
            return seq.toString().trim().isEmpty();
        }
        if (val instanceof Collection<?> col) {
            return col.isEmpty();
        }
        if (val instanceof Map<?, ?> map) {
            return map.isEmpty();
        }
        return false;
    }
}
