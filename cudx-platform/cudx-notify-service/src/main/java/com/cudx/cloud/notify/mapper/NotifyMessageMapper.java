package com.cudx.cloud.notify.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.notify.entity.NotifyMessageEntity;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;

/**
 * 站内信消息主表 Mapper。
 */
@Mapper
public interface NotifyMessageMapper extends BaseMapper<NotifyMessageEntity> {

    /**
     * 基于 {@code (tenant_id, biz_event_id)} 部分唯一索引执行原生 {@code ON CONFLICT DO NOTHING} 幂等插入。
     * <p>
     * 避免并发冲突触发 PostgreSQL 事务进入 aborted 状态导致同事务后续查询失败（MSG-02）。
     *
     * @param entity 通知消息实体
     * @return 实际插入行数（1 表示胜出落库，0 表示并发重复已被忽略）
     */
    @Insert("""
            INSERT INTO notify_center.notify_message (
                id, tenant_id, org_id, biz_event_id, category, level, channel,
                title, content, biz_type, biz_id, link_url, sender_id, sender_name,
                extra_json, created_at
            ) VALUES (
                #{id}, #{tenantId}, #{orgId}, #{bizEventId}, #{category}, #{level}, #{channel},
                #{title}, #{content}, #{bizType}, #{bizId}, #{linkUrl}, #{senderId}, #{senderName},
                CAST(#{extraJson} AS jsonb), #{createdAt}
            )
            ON CONFLICT (tenant_id, biz_event_id) WHERE biz_event_id IS NOT NULL DO NOTHING
            """)
    int insertIgnoreConflict(NotifyMessageEntity entity);
}
