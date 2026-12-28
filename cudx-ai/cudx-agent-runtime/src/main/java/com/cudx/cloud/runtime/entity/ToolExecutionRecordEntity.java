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

    @TableId(type = IdType.INPUT)
    private UUID id;

    private String tenantId;

    private String idempotencyKey;

    private String runId;

    private UUID sessionId;

    private String userId;

    private String endpointCode;

    private String httpMethod;

    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String paramsJson;

    private String status;

    private String resultPayload;

    private String approvedBy;

    private OffsetDateTime approvedAt;

    private String rejectReason;

    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
