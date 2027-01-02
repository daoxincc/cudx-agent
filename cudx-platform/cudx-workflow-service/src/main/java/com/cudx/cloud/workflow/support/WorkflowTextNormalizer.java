package com.cudx.cloud.workflow.support;

import java.util.Locale;

/**
 * 工作流文本与选项值大小写无关归一化工具。
 * <p>
 * 作为表单静态选项唯一性校验与条件分支文本比较的唯一真相源，
 * 消除 {@link String#equalsIgnoreCase(String)} 与 {@link String#toLowerCase(Locale)} 在少数 Unicode 字符对
 * （如 {@code I}/{@code ı}、{@code σ}/{@code ς}）上的口径分歧。
 */
public final class WorkflowTextNormalizer {

    private WorkflowTextNormalizer() {
    }

    /**
     * 将文本去除首尾空白并按 {@link Locale#ROOT} 统一转为 Unicode 小写形式，用于忽略大小写的唯一性与相等比较。
     *
     * @param raw 原始文本（可为 {@code null}）
     * @return 归一化后的比较键，{@code null} 返回空字符串
     */
    public static String normalizeCaseInsensitive(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * 按统一 Unicode 小写口径判断两段文本在忽略首尾空白与大小写后是否相等。
     *
     * @param left  左侧文本
     * @param right 右侧文本
     * @return 归一化后相等返回 {@code true}
     */
    public static boolean equalsCaseInsensitive(String left, String right) {
        return normalizeCaseInsensitive(left).equals(normalizeCaseInsensitive(right));
    }
}
