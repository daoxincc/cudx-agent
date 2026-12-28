package com.cudx.cloud.runtime.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.runtime.entity.ChatMessageEntity;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 对话消息 MyBatis-Plus Mapper 接口。
 */
public interface ChatMessageMapper extends BaseMapper<ChatMessageEntity> {

    /**
     * 聚合查询指定会话累计消耗的输入、输出与缓存 Token 统计。
     *
     * @param sessionId 会话 ID
     * @return Token 统计行
     */
    @Select("""
            SELECT COALESCE(SUM(prompt_tokens), 0)     AS prompt_tokens,
                   COALESCE(SUM(completion_tokens), 0) AS completion_tokens,
                   COALESCE(SUM(cached_tokens), 0)     AS cached_tokens
            FROM agent_runtime.chat_message
            WHERE session_id = #{sessionId}
            """)
    Map<String, Object> selectSessionTokenUsage(@Param("sessionId") UUID sessionId);

    /**
     * 按时间正序查询指定会话的全部历史消息。
     *
     * @param sessionId 会话 ID
     * @return 历史消息列表
     */
    @Select("""
            SELECT id, session_id, role, content, thinking_content,
                   thought_steps::text AS thought_steps,
                   citations::text AS citations,
                   prompt_tokens, completion_tokens, cached_tokens,
                   status, created_at
            FROM agent_runtime.chat_message
            WHERE session_id = #{sessionId}
            ORDER BY created_at ASC
            """)
    List<Map<String, Object>> selectMessagesBySessionId(@Param("sessionId") UUID sessionId);

    /**
     * 完整落库指定消息的思考链步骤与引用来源（JSONB），防止刷新页面后丢失。
     *
     * @param messageId        消息 ID
     * @param thoughtStepsJson 思考链步骤 JSON 数组
     * @param citationsJson    引用来源 JSON 数组
     */
    @Update("""
            UPDATE agent_runtime.chat_message
            SET thought_steps = CAST(#{thoughtStepsJson} AS jsonb),
                citations     = CAST(#{citationsJson} AS jsonb)
            WHERE id = #{messageId}
            """)
    void updateRichMetadataJson(@Param("messageId") UUID messageId,
                                @Param("thoughtStepsJson") String thoughtStepsJson,
                                @Param("citationsJson") String citationsJson);
}
