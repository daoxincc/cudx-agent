package com.cudx.cloud.admin.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * Trace 与外部动作回执事后补记关联实体，对应 {@code platform_admin.agent_trace_receipt}（Wave 1 G3）。
 */
@Data
@TableName("platform_admin.agent_trace_receipt")
public class AgentTraceReceiptEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;
    private String tenantId;
    private String traceId;
    private String runId;
    private UUID bundleId;
    private UUID agentVersionId;
    private UUID modelSnapshotId;
    private UUID actionId;
    private String externalReceiptId;
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
