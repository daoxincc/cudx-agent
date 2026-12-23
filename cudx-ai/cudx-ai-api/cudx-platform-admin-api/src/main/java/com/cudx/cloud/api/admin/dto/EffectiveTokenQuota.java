package com.cudx.cloud.api.admin.dto;

import com.cudx.cloud.api.admin.enums.QuotaExceedAction;
import com.cudx.cloud.api.admin.enums.QuotaScopeType;

/**
 * 经多级优先级解析后的有效 Token 配额策略及当前周期基线用量快照。
 *
 * @param matchedScope      实际命中的配额维度（未配置任何规则时为 {@code null}）
 * @param dailyTokenLimit   每日 Token 上限（{@code -1} 表示不限制，{@code 0} 表示禁用）
 * @param monthlyTokenLimit 每月 Token 上限（{@code -1} 表示不限制，{@code 0} 表示禁用）
 * @param exceedAction      超额处理动作（BLOCK / WARN）
 * @param warnThresholdPct  预警阈值百分比
 * @param dailyUsedTokens   数据库账本中当日已消耗总 Token（用于缓存冷启动回填）
 * @param monthlyUsedTokens 数据库账本中当月已消耗总 Token（用于缓存冷启动回填）
 */
public record EffectiveTokenQuota(
        QuotaScopeType matchedScope,
        long dailyTokenLimit,
        long monthlyTokenLimit,
        QuotaExceedAction exceedAction,
        int warnThresholdPct,
        long dailyUsedTokens,
        long monthlyUsedTokens
) {
    /**
     * 无任何限制的默认放行快照。
     *
     * @return 不限额快照
     */
    public static EffectiveTokenQuota unlimited() {
        return new EffectiveTokenQuota(null, -1L, -1L, QuotaExceedAction.BLOCK, 80, 0L, 0L);
    }
}
