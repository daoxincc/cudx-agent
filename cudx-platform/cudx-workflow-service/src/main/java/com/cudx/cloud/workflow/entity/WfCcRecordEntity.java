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

    @TableId(value = "id", type = IdType.INPUT)
    private UUID id;

    @TableField("tenant_id")
    private String tenantId;

    @TableField("instance_id")
    private UUID instanceId;

    @TableField("flow_name")
    private String flowName;

    @TableField("instance_title")
    private String instanceTitle;

    @TableField("node_id")
    private String nodeId;

    @TableField("user_id")
    private String userId;

    @TableField("user_name")
    private String userName;

    @TableField("is_read")
    @JsonProperty("isRead")
    private Boolean read;

    @TableField("read_at")
    private OffsetDateTime readAt;

    @TableField(value = "created_at", fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
