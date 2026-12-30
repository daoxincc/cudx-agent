package com.cudx.cloud.runtime.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableName;
import com.cudx.cloud.common.mybatis.handler.PostgresJsonbTypeHandler;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * Agent 工具调用幂等与 HITL 审批记录实体（对应 {@code agent_runtime.tool_execution_record}）。
 */
@Data
@TableName(value = "agent_runtime.tool_execution_record", autoResultMap = true)
public class ToolExecutionRecordEntity {

    /** 工具执行记录主键 ID */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 租户 ID */
    private String tenantId;

    /** 幂等键（同一租户下唯一） */
    private String idempotencyKey;

    /** 关联运行任务 ID */
    private String runId;

    /** 关联会话 ID */
    private UUID sessionId;

    /** 发起用户 ID */
    private String userId;

    /** 调用的工具端点编码 */
    private String endpointCode;

    /** HTTP 请求方法（如 GET / POST / PUT / DELETE） */
    private String httpMethod;

    /** 工具调用入参快照（JSONB） */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String paramsJson;

    /** 执行与审批状态（PENDING_APPROVAL / APPROVED / REJECTED / RUNNING / SUCCEEDED / FAILED） */
    private String status;

    /** 工具执行结果载荷 */
    private String resultPayload;

    /** 审批人用户 ID */
    private String approvedBy;

    /** 审批处理时间 */
    private OffsetDateTime approvedAt;

    /** 审批拒绝原因 */
    private String rejectReason;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    /** 更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
