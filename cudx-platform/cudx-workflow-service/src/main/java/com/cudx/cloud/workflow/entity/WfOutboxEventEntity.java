package com.cudx.cloud.workflow.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.cudx.cloud.workflow.config.PgJsonbStringTypeHandler;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 受控动作确认生效后的本地回写 Outbox 补偿实体，对应 {@code workflow_center.wf_outbox_event}。
 */
@Data
@TableName(value = "workflow_center.wf_outbox_event", autoResultMap = true)
public class WfOutboxEventEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;
    private String tenantId;
    private UUID actionId;
    private UUID instanceId;
    private String eventType;
    private String dedupKey;

    @TableField(typeHandler = PgJsonbStringTypeHandler.class)
    private String payloadJson;

    /** 状态：PENDING / PROCESSING / DONE / FAILED */
    private String status;
    private Integer retryCount;
    private OffsetDateTime nextRetryAt;
    private String lastError;
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
