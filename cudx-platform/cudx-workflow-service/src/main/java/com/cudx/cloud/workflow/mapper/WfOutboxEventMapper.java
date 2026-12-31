package com.cudx.cloud.workflow.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.workflow.entity.WfOutboxEventEntity;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.UUID;

/**
 * 受控动作 Outbox 回写事件 Mapper。
 */
@Mapper
public interface WfOutboxEventMapper extends BaseMapper<WfOutboxEventEntity> {

    /**
     * 按 {@code (tenant_id, dedup_key)} 幂等插入 Outbox 事件，唯一键冲突时静默跳过。
     *
     * @param event Outbox 事件实体
     * @return 实际插入行数（1 表示新建，0 表示已存在）
     */
    @Insert("""
            INSERT INTO workflow_center.wf_outbox_event (
                id, tenant_id, action_id, instance_id, event_type, dedup_key,
                payload_json, status, retry_count, next_retry_at, last_error, created_at, updated_at
            ) VALUES (
                #{event.id}, #{event.tenantId}, #{event.actionId}, #{event.instanceId},
                #{event.eventType}, #{event.dedupKey}, CAST(#{event.payloadJson} AS jsonb),
                #{event.status}, #{event.retryCount}, #{event.nextRetryAt},
                #{event.lastError}, #{event.createdAt}, #{event.updatedAt}
            )
            ON CONFLICT (tenant_id, dedup_key) DO NOTHING
            """)
    int insertIgnoreConflict(@Param("event") WfOutboxEventEntity event);

    /**
     * 行锁查询单条 Outbox 事件（FOR UPDATE），防止多实例并发重复投递。
     *
     * @param id 事件 ID
     * @return Outbox 事件实体
     */
    // 加锁必须访问数据库，锁后重读不能命中当前事务加锁前的查询缓存。
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
            SELECT id, tenant_id, action_id, instance_id, event_type, dedup_key,
                   payload_json::text AS payload_json, status, retry_count, next_retry_at, last_error, created_at, updated_at
            FROM workflow_center.wf_outbox_event
            WHERE id = #{id}
            FOR UPDATE
            """)
    WfOutboxEventEntity lockByIdForUpdate(@Param("id") UUID id);
}
