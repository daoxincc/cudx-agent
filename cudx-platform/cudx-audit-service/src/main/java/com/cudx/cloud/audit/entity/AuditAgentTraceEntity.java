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

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 全局单调递增序列号（用于哈希链排序与防篡改校验） */
    @TableField(insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private Long seqNo;

    /** 租户 ID */
    private String tenantId;

    /** 会话 ID */
    private String sessionId;

    /** 对话轮次 ID */
    private String turnId;

    /** 执行步骤 ID */
    private String stepId;

    /** 步骤类型（如 LLM / TOOL / HANDOFF / GUARDRAIL / APPROVAL 等） */
    private String stepType;

    /** 分布式链路追踪 ID */
    private String traceId;

    /** 操作者 ID */
    private String actorId;

    /** 操作者名称 */
    private String actorName;

    /** 执行智能体名称 */
    private String agentName;

    /** 交接发起方智能体名称 */
    private String sourceAgent;

    /** 交接目标方智能体名称 */
    private String targetAgent;

    /** 多智能体交接上下文摘要 */
    private String handoffSummary;

    /** 多智能体交接状态 */
    private String handoffStatus;

    /** 调用工具名称 */
    private String toolName;

    /** 工具调用入参（JSON 字符串） */
    private String toolArgs;

    /** 工具调用返回结果（JSON 字符串） */
    private String toolResult;

    /** 风险等级（如 LOW / MEDIUM / HIGH / CRITICAL） */
    private String riskLevel;

    /** 使用的模型名称 */
    private String modelName;

    /** 提示词版本号 */
    private String promptVersion;

    /** 模型调用参数配置（JSON 字符串） */
    private String modelParams;

    /** 输入 Token 数量 */
    private Integer inputTokens;

    /** 输出 Token 数量 */
    private Integer outputTokens;

    /** 总消耗 Token 数量 */
    private Integer totalTokens;

    /** 预估调用费用 */
    private BigDecimal estimatedCost;

    /** 步骤执行耗时（毫秒） */
    private Long latencyMs;

    /** 执行状态（如 SUCCESS / FAILED） */
    private String status;

    /** 失败错误信息 */
    private String errorMessage;

    /** 人工审批状态 */
    private String approvalStatus;

    /** 审批人 ID */
    private String approverId;

    /** 审批人名称 */
    private String approverName;

    /** 审批意见 */
    private String approvalComment;

    /** 安全护栏类型 */
    private String guardrailType;

    /** 是否被安全护栏拦截 */
    private Boolean blocked;

    /** 安全护栏检测与拦截详情 */
    private String guardrailDetail;

    /** 输入内容摘要 */
    private String inputSummary;

    /** 输出内容摘要 */
    private String outputSummary;

    /** 前一条审计记录的防篡改哈希值 */
    private String prevHash;

    /** 当前审计记录的防篡改哈希值 */
    private String recordHash;

    /** 是否已冷归档 */
    private Boolean archived;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
