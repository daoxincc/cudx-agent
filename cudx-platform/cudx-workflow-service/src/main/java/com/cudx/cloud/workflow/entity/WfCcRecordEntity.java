package com.cudx.cloud.workflow.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 工作流抄送记录实体（对应 {@code workflow_center.wf_cc_record}）。
 */
@Data
@TableName("workflow_center.wf_cc_record")
public class WfCcRecordEntity {

    /** 主键 ID（UUIDv7） */
    @TableId(value = "id", type = IdType.INPUT)
    private UUID id;

    /** 所属租户 ID */
    @TableField("tenant_id")
    private String tenantId;

    /** 关联的流程实例 ID */
    @TableField("instance_id")
    private UUID instanceId;

    /** 流程名称冗余快照 */
    @TableField("flow_name")
    private String flowName;

    /** 流程实例标题冗余快照 */
    @TableField("instance_title")
    private String instanceTitle;

    /** 触发抄送的节点 ID */
    @TableField("node_id")
    private String nodeId;

    /** 抄送接收人用户 ID */
    @TableField("user_id")
    private String userId;

    /** 抄送接收人姓名快照 */
    @TableField("user_name")
    private String userName;

    /** 是否已读 */
    @TableField("is_read")
    @JsonProperty("isRead")
    private Boolean read;

    /** 已读时间 */
    @TableField("read_at")
    private OffsetDateTime readAt;

    /** 创建时间 */
    @TableField(value = "created_at", fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
