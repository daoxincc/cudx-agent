package com.cudx.cloud.workflow.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 人工审批任务实体，对应 {@code workflow_center.wf_task}。
 */
@Data
@TableName("workflow_center.wf_task")
public class WfTaskEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;
    private String tenantId;
    private UUID orgId;
    private UUID instanceId;
    private UUID nodeExecutionId;
    private String flowName;
    private String instanceTitle;
    private String starterName;
    private String nodeId;
    private String nodeName;
    private String assigneeId;
    private String assigneeName;
    private String approvalMode;
    private Integer sequenceOrder;
    private String status;
    private String comment;
    /** 关联的受控外部动作 ID（仅受控写流程审批待办有值） */
    private UUID actionId;
    /** 下次催办提醒时间（催办不会推迟 dueAt 审批失效硬截止时间） */
    private OffsetDateTime remindAt;
    private OffsetDateTime dueAt;
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
    private OffsetDateTime handledAt;
}
