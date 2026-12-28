package com.cudx.cloud.runtime.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.runtime.entity.ChatSessionEntity;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 对话会话 MyBatis-Plus Mapper 接口。
 */
public interface ChatSessionMapper extends BaseMapper<ChatSessionEntity> {

    /**
     * 按租户、用户与当前激活组织在 SQL 层过滤并查询最近更新的 50 条会话列表（置顶优先，附带各会话累计 Token 消耗统计）。
     *
     * @param tenantId 租户标识
     * @param userId   当前用户 ID
     * @param orgId    当前激活组织 ID（可为空）
     * @return 会话列表
     */
    @Select("""
            <script>
            SELECT s.id, s.org_id, s.user_id, s.title, s.agent_app_id, s.model_definition_id, s.web_search_enabled,
                   s.is_pinned, s.pinned_at, s.created_at, s.updated_at,
                   COALESCE((SELECT SUM((m.token_usage->>'promptTokens')::bigint)
                             FROM agent_runtime.chat_message m
                             WHERE m.session_id = s.id AND m.token_usage->>'promptTokens' IS NOT NULL), 0) AS prompt_tokens,
                   COALESCE((SELECT SUM((m.token_usage->>'completionTokens')::bigint)
                             FROM agent_runtime.chat_message m
                             WHERE m.session_id = s.id AND m.token_usage->>'completionTokens' IS NOT NULL), 0) AS completion_tokens,
                   COALESCE((SELECT SUM((m.token_usage->>'cachedTokens')::bigint)
                             FROM agent_runtime.chat_message m
                             WHERE m.session_id = s.id AND m.token_usage->>'cachedTokens' IS NOT NULL), 0) AS cached_tokens
            FROM agent_runtime.chat_session s
            WHERE s.tenant_id = #{tenantId}
              AND s.user_id = #{userId}
              <if test="orgId != null">
                  AND (s.org_id IS NULL OR s.org_id = #{orgId})
              </if>
            ORDER BY s.is_pinned DESC, s.pinned_at DESC NULLS LAST, s.updated_at DESC
            LIMIT 50
            </script>
            """)
    List<Map<String, Object>> selectRecentSessionsWithUsage(@Param("tenantId") String tenantId,
                                                            @Param("userId") String userId,
                                                            @Param("orgId") UUID orgId);
}
