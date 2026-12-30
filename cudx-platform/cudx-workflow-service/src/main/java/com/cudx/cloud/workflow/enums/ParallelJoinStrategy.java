package com.cudx.cloud.workflow.enums;

import java.util.Locale;

/**
 * 并行汇聚网关（JOIN）汇聚策略枚举。
 */
public enum ParallelJoinStrategy {
    /** 全量汇聚：等待所有上游入边分支到达后再推进下游 */
    ALL,
    /** 任一汇聚：任一上游入边分支到达后即推进下游 */
    ANY;

    /**
     * 安全解析汇聚策略，空值或非法值默认回退为 {@link #ALL}。
     *
     * @param raw 原始策略配置值
     * @return 解析后的汇聚策略枚举
     */
    public static ParallelJoinStrategy parseOrDefault(Object raw) {
        if (raw == null || String.valueOf(raw).isBlank()) {
            return ALL;
        }
        try {
            return ParallelJoinStrategy.valueOf(String.valueOf(raw).trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return ALL;
        }
    }
}
