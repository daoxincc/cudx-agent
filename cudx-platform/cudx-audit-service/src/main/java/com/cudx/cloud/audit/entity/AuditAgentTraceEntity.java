package com.cudx.cloud.audit.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * Agent 全链路审计轨迹实体类，对应表 {@code audit_center.audit_agent_trace}。
 */
@Data
@TableName("audit_center.audit_agent_trace")
public class AuditAgentTraceEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;

    @TableField(insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private Long seqNo;

    private String tenantId;
    private String sessionId;
    private String turnId;
    private String stepId;
    private String stepType;
    private String traceId;
    private String actorId;
    private String actorName;
    private String agentName;
    private String sourceAgent;
    private String targetAgent;
    private String handoffSummary;
    private String handoffStatus;
    private String toolName;
    private String toolArgs;
    private String toolResult;
    private String riskLevel;
    private String modelName;
    private String promptVersion;
    private String modelParams;
    private Integer inputTokens;
    private Integer outputTokens;
    private Integer totalTokens;
    private BigDecimal estimatedCost;
    private Long latencyMs;
    private String status;
    private String errorMessage;
    private String approvalStatus;
    private String approverId;
    private String approverName;
    private String approvalComment;
    private String guardrailType;
    private Boolean blocked;
    private String guardrailDetail;
    private String inputSummary;
    private String outputSummary;
    private String prevHash;
    private String recordHash;
    private Boolean archived;
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
