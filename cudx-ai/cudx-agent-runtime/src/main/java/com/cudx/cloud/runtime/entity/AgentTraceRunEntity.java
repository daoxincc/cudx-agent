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
 * Agent 全链路运行轨迹汇总实体（对应 {@code agent_runtime.agent_trace_run}）。
 */
@Data
@TableName(value = "agent_runtime.agent_trace_run", autoResultMap = true)
public class AgentTraceRunEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;

    private String runId;

    private String traceId;

    private String tenantId;

    private UUID orgId;

    private String userId;

    private String username;

    private String sessionId;

    private String sourceScene;

    private UUID agentAppId;

    private String agentCode;

    private String agentVersion;

    private String promptVersion;

    private String modelName;

    private String providerType;

    private String status;

    private String errorMessage;

    private Boolean hasError;

    private Boolean hasHitl;

    private String inputPreview;

    private String outputPreview;

    private Long ttftMs;

    private Long totalDurationMs;

    private Long promptTokens;

    private Long completionTokens;

    private Long cachedTokens;

    private Long totalTokens;

    private BigDecimal estimatedCost;

    private Integer spanCount;

    private Integer toolCallCount;

    private Integer toolErrorCount;

    private Integer ragCallCount;

    private Integer ragHitCount;

    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String metadata;

    private OffsetDateTime startedAt;

    private OffsetDateTime endedAt;

    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
