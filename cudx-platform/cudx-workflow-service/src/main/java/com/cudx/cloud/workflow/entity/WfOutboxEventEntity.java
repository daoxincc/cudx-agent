package com.cudx.cloud.workflow.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.cudx.cloud.workflow.mapper.typehandler.PgJsonbStringTypeHandler;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 受控动作确认生效后的本地回写 Outbox 补偿实体，对应 {@code workflow_center.wf_outbox_event}。
 */
@Data
@TableName(value = "workflow_center.wf_outbox_event", autoResultMap = true)
public class WfOutboxEventEntity {

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 所属租户 ID */
    private String tenantId;

    /** 关联的受控外部动作 ID */
    private UUID actionId;

    /** 关联的流程实例 ID */
    private UUID instanceId;

    /** Outbox 事件类型（如 ACTION_CONFIRMED_WRITEBACK） */
    private String eventType;

    /** 幂等防重键（租户内唯一） */
    private String dedupKey;

    /** 事件载荷内容（JSONB） */
    @TableField(typeHandler = PgJsonbStringTypeHandler.class)
    private String payloadJson;

    /** 状态：PENDING / PROCESSING / DONE / FAILED */
    private String status;

    /** 已重试次数 */
    private Integer retryCount;

    /** 下次计划重试时间 */
    private OffsetDateTime nextRetryAt;

    /** 最近一次失败错误信息 */
    private String lastError;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    /** 最后更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
