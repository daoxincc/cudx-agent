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
 * 工作流受控外部写动作实体，对应 {@code workflow_center.wf_controlled_action}（Wave 1 G1/G2）。
 * <p>
 * 主键 {@code id} 即跨重试、跨 Run 保持不变的稳定 {@code action_id}，
 * 创建审批待办时即落库绑定规范化参数摘要与业务对象版本，确保审批通过后执行前可严格复核。
 */
@Data
@TableName(value = "workflow_center.wf_controlled_action", autoResultMap = true)
public class WfControlledActionEntity {

    /** 主键 ID（UUIDv7，即跨重试、跨 Run 稳定不变的 action_id） */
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

    /** 关联的运行批次 ID */
    private String runId;

    /** 提出该受控动作的来源 Agent 应用 ID（创建动作时固化，杜绝并行多 Agent 串权） */
    private UUID sourceAgentAppId;

    /** 提出该受控动作的来源 Agent 应用编码（创建动作时固化） */
    private String sourceAgentAppCode;

    /** 提出该受控动作的来源 AI_AGENT 节点执行 ID（创建动作时固化） */
    private UUID sourceAgentNodeExecId;

    /** 受控外部动作编码 */
    private String actionCode;

    /** 受控动作契约版本号 */
    private String actionVersion;

    /** 目标外部集成端点编码 */
    private String endpointCode;

    /** 目标业务对象 ID */
    private String bizObjectId;

    /** 目标业务对象版本号（审批与执行前复核防并发漂移） */
    private String bizObjectVersion;

    /** 规范化后的执行参数（JSONB） */
    @TableField(typeHandler = PgJsonbStringTypeHandler.class)
    private String normalizedParams;

    /** 规范化参数摘要哈希（用于审批前后一致性校验） */
    private String paramsHash;

    /** 流程发起人用户 ID */
    private String starterId;

    /** 最终审批人用户 ID */
    private String approverId;

    /** 审批通过时间 */
    private OffsetDateTime approvedAt;

    /** 生命周期状态：见 ControlledActionStatus */
    private String status;

    /** 外部系统返回的确认回执号 */
    private String externalReceiptId;

    /** 外部系统返回的消息或错误摘要 */
    private String externalMessage;

    /** 本地回写状态：PENDING / DONE / FAILED */
    private String writebackStatus;

    /** 异常对账人工认领处理人 */
    private String reconcileAssignee;

    /** 已尝试执行次数 */
    private Integer attemptCount;

    /** 当前执行租约持有者标识 */
    private String leaseOwner;

    /** 当前执行租约过期时间 */
    private OffsetDateTime leaseUntil;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    /** 最后更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
