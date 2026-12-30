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
 * 工作流受控外部写动作实体，对应 {@code workflow_center.wf_controlled_action}（Wave 1 G1/G2）。
 * <p>
 * 主键 {@code id} 即跨重试、跨 Run 保持不变的稳定 {@code action_id}，
 * 创建审批待办时即落库绑定规范化参数摘要与业务对象版本，确保审批通过后执行前可严格复核。
 */
@Data
@TableName(value = "workflow_center.wf_controlled_action", autoResultMap = true)
public class WfControlledActionEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;
    private String tenantId;
    private UUID orgId;
    private UUID instanceId;
    private UUID nodeExecutionId;
    private String runId;
    /** 提出该受控动作的来源 Agent 应用 ID（创建动作时固化，杜绝并行多 Agent 串权） */
    private UUID sourceAgentAppId;
    /** 提出该受控动作的来源 Agent 应用编码（创建动作时固化） */
    private String sourceAgentAppCode;
    /** 提出该受控动作的来源 AI_AGENT 节点执行 ID（创建动作时固化） */
    private UUID sourceAgentNodeExecId;
    private String actionCode;
    private String actionVersion;
    private String endpointCode;
    private String bizObjectId;
    private String bizObjectVersion;
    @TableField(typeHandler = PgJsonbStringTypeHandler.class)
    private String normalizedParams;
    private String paramsHash;
    private String starterId;
    private String approverId;
    private OffsetDateTime approvedAt;
    /** 生命周期状态：见 ControlledActionStatus */
    private String status;
    private String externalReceiptId;
    private String externalMessage;
    /** 本地回写状态：PENDING / DONE / FAILED */
    private String writebackStatus;
    private String reconcileAssignee;
    private Integer attemptCount;
    private String leaseOwner;
    private OffsetDateTime leaseUntil;
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
