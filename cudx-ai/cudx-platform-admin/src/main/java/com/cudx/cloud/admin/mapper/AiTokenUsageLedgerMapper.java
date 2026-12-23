package com.cudx.cloud.admin.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.admin.entity.AiTokenUsageLedgerEntity;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * AI Token 周期用量账本数据访问接口（提供原子 UPSERT 累加，防止并发覆盖）。
 */
@Mapper
public interface AiTokenUsageLedgerMapper extends BaseMapper<AiTokenUsageLedgerEntity> {

    /**
     * 原子累加指定归属主体与周期的 Token 消耗统计（存在则累加，不存在则插入）。
     *
     * @param entity 待累加的账本增量对象
     * @return 影响行数
     */
    @Insert("""
            INSERT INTO platform_admin.ai_token_usage_ledger (
                id, tenant_id, usage_scene, owner_type, owner_id, owner_name,
                period_type, period_key, prompt_tokens, completion_tokens,
                cached_tokens, total_tokens, estimated_cost, request_count, warned, updated_at
            ) VALUES (
                #{e.id}, #{e.tenantId}, #{e.usageScene}, #{e.ownerType}, #{e.ownerId}, #{e.ownerName},
                #{e.periodType}, #{e.periodKey}, #{e.promptTokens}, #{e.completionTokens},
                #{e.cachedTokens}, #{e.totalTokens}, #{e.estimatedCost}, #{e.requestCount}, FALSE, NOW()
            )
            ON CONFLICT (tenant_id, usage_scene, owner_type, owner_id, period_type, period_key)
            DO UPDATE SET
                owner_name        = CASE WHEN EXCLUDED.owner_name <> '' THEN EXCLUDED.owner_name ELSE platform_admin.ai_token_usage_ledger.owner_name END,
                prompt_tokens     = platform_admin.ai_token_usage_ledger.prompt_tokens + EXCLUDED.prompt_tokens,
                completion_tokens = platform_admin.ai_token_usage_ledger.completion_tokens + EXCLUDED.completion_tokens,
                cached_tokens     = platform_admin.ai_token_usage_ledger.cached_tokens + EXCLUDED.cached_tokens,
                total_tokens      = platform_admin.ai_token_usage_ledger.total_tokens + EXCLUDED.total_tokens,
                estimated_cost    = platform_admin.ai_token_usage_ledger.estimated_cost + EXCLUDED.estimated_cost,
                request_count     = platform_admin.ai_token_usage_ledger.request_count + EXCLUDED.request_count,
                updated_at        = NOW()
            """)
    int upsertIncrement(@Param("e") AiTokenUsageLedgerEntity entity);
}
