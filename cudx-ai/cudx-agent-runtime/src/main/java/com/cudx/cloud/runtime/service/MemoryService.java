package com.cudx.cloud.runtime.service;

import com.cudx.cloud.runtime.entity.LongTermMemoryEntity;

import java.util.List;
import java.util.UUID;

/**
 * 三级记忆（长期记忆 + 滚动摘要）业务服务接口。
 */
public interface MemoryService {

    /**
     * 新增或编辑长期记忆命令参数。
     *
     * @param category   记忆类别（PROFILE / FACT / EPISODIC）
     * @param content    记忆内容
     * @param importance 重要度（0~1，可为空）
     * @param agentId    关联 Agent 标识（可为空）
     */
    record SaveMemoryCommand(String category, String content, Float importance, String agentId) {}

    /** 查询当前登录用户的全部活跃长期记忆。 */
    List<LongTermMemoryEntity> listMyMemories(String category, String keyword);

    /** 用户手动新增一条长期记忆。 */
    UUID createMyMemory(SaveMemoryCommand cmd);

    /** 用户编辑自己的一条长期记忆。 */
    void updateMyMemory(UUID memoryId, SaveMemoryCommand cmd);

    /** 用户删除自己的一条长期记忆。 */
    void deleteMyMemory(UUID memoryId);

    /**
     * 对话前召回与当前问题最相关的长期记忆条目，并递增召回计数。
     *
     * @param tenantId 租户 ID
     * @param userId   用户 ID
     * @param agentId  Agent 标识
     * @param query    当前用户提问
     * @return 召回的记忆列表（至多 5 条）
     */
    List<LongTermMemoryEntity> recallRelevantMemories(String tenantId, String userId, String agentId, String query);

    /**
     * 对话结束后异步提炼用户偏好/事实写入长期记忆（自动去重防重复）。
     *
     * @param tenantId  租户 ID
     * @param userId    用户 ID
     * @param agentId   Agent 标识
     * @param sessionId 来源会话 ID
     * @param userText  本轮用户输入
     */
    void extractAndSaveMemoryAsync(String tenantId, String userId, String agentId, UUID sessionId, String userText);
}
