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

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 所属租户 ID */
    private String tenantId;

    /** 所属组织机构 ID */
    private UUID orgId;

    /** 关联的流程实例 ID */
    private UUID instanceId;

    /** 关联的节点执行记录 ID */
    private UUID nodeExecutionId;

    /** 流程名称冗余快照 */
    private String flowName;

    /** 流程实例标题冗余快照 */
    private String instanceTitle;

    /** 流程发起人姓名冗余快照 */
    private String starterName;

    /** 审批节点 ID */
    private String nodeId;

    /** 审批节点名称 */
    private String nodeName;

    /** 审批人用户 ID */
    private String assigneeId;

    /** 审批人姓名快照 */
    private String assigneeName;

    /** 审批模式：ANY（或签）/ ALL（会签）/ SEQUENTIAL（依次审批） */
    private String approvalMode;

    /** 依次审批顺序号 */
    private Integer sequenceOrder;

    /** 任务状态：PENDING / WAITING_TURN / APPROVED / REJECTED / TRANSFERRED / CANCELLED / EXPIRED */
    private String status;

    /** 审批意见备注 */
    private String comment;

    /** 关联的受控外部动作 ID（仅受控写流程审批待办有值） */
    private UUID actionId;

    /** 下次催办提醒时间（催办不会推迟 dueAt 审批失效硬截止时间） */
    private OffsetDateTime remindAt;

    /** 审批失效硬截止时间 */
    private OffsetDateTime dueAt;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    /** 办理完成时间 */
    private OffsetDateTime handledAt;
}
