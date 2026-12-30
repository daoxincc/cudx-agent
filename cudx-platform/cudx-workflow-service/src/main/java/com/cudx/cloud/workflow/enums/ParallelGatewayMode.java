package com.cudx.cloud.workflow.enums;

import java.util.Locale;

/**
 * 并行网关节点运行模式枚举。
 */
public enum ParallelGatewayMode {
    /** 并行分叉模式，向所有出边分支广播推进 */
    FORK,
    /** 并行汇聚模式，按汇聚策略等待上游分支合流 */
    JOIN;

    /**
     * 安全解析并行网关模式，空值或非法值默认回退为 {@link #FORK}。
     *
     * @param raw 原始模式配置值
     * @return 解析后的并行网关模式枚举
     */
    public static ParallelGatewayMode parseOrDefault(Object raw) {
        if (raw == null || String.valueOf(raw).isBlank()) {
            return FORK;
        }
        try {
            return ParallelGatewayMode.valueOf(String.valueOf(raw).trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return FORK;
        }
    }
}
