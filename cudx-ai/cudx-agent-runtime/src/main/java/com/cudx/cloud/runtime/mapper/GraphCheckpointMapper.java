package com.cudx.cloud.runtime.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;

/**
 * Agent 执行检查点（{@code agent_runtime.graph_checkpoint}）持久化 Mapper。
 */
public interface GraphCheckpointMapper {

    /**
     * 幂等写入或更新单条执行检查点快照（用于 HITL 挂起与续跑状态保存）。
     *
     * @param threadId     会话或运行线程标识
     * @param checkpointId 检查点唯一标识
     * @param nodeName     节点或工具编码
     * @param stateJson    状态负载 JSON
     * @param metadataJson 元数据 JSON
     */
    @Insert("""
            INSERT INTO agent_runtime.graph_checkpoint
                (thread_id, checkpoint_id, parent_checkpoint_id, node_name, state_payload, metadata, created_at)
            VALUES
                (#{threadId}, #{checkpointId}, NULL, #{nodeName}, CAST(#{stateJson} AS jsonb), CAST(#{metadataJson} AS jsonb), NOW())
            ON CONFLICT (thread_id, checkpoint_id) DO UPDATE
            SET state_payload = EXCLUDED.state_payload,
                metadata = EXCLUDED.metadata
            """)
    void upsertCheckpoint(
            @Param("threadId") String threadId,
            @Param("checkpointId") String checkpointId,
            @Param("nodeName") String nodeName,
            @Param("stateJson") String stateJson,
            @Param("metadataJson") String metadataJson
    );
}
