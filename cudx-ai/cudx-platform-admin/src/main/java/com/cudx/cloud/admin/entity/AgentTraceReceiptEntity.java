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

    /** 主键 ID */
    @TableId(type = IdType.INPUT)
    private UUID id;
    /** 租户 ID */
    private String tenantId;
    /** 链路追踪 ID */
    private String traceId;
    /** 执行运行 ID */
    private String runId;
    /** 关联候选发布包 ID */
    private UUID bundleId;
    /** 关联 Agent 应用版本 ID */
    private UUID agentVersionId;
    /** 关联不可变模型配置快照 ID */
    private UUID modelSnapshotId;
    /** 关联外部动作 ID */
    private UUID actionId;
    /** 外部动作回执 ID */
    private String externalReceiptId;
    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
    /** 更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
