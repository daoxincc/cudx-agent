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

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * Agent 全链路层级化 Span 节点实体（对应 {@code agent_runtime.agent_trace_span}）。
 */
@Data
@TableName(value = "agent_runtime.agent_trace_span", autoResultMap = true)
public class AgentTraceSpanEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;

    private String spanId;

    private String parentSpanId;

    private String runId;

    private String traceId;

    private String tenantId;

    private UUID orgId;

    private String spanType;

    private String spanName;

    private String status;

    private Integer seqNo;

    private OffsetDateTime startedAt;

    private OffsetDateTime endedAt;

    private Long durationMs;

    private Long ttftMs;

    private String modelName;

    private String promptVersion;

    private Long promptTokens;

    private Long completionTokens;

    private Long cachedTokens;

    private Long totalTokens;

    private BigDecimal estimatedCost;

    private String toolName;

    private Boolean idempotentHit;

    private Integer ragHitCount;

    private String errorCode;

    private String errorMessage;

    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String inputPayload;

    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String outputPayload;

    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String metadata;

    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
