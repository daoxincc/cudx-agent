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

    /** Span 节点主键 ID */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** Span 唯一标识 */
    private String spanId;

    /** 父级 Span 标识 */
    private String parentSpanId;

    /** 所属运行任务 ID */
    private String runId;

    /** 所属全链路追踪 Trace ID */
    private String traceId;

    /** 租户 ID */
    private String tenantId;

    /** 归属组织 ID */
    private UUID orgId;

    /** Span 类型（如 LLM / TOOL / RAG / GRAPH_NODE 等） */
    private String spanType;

    /** Span 节点名称 */
    private String spanName;

    /** 节点执行状态（SUCCESS / ERROR 等） */
    private String status;

    /** 同级执行序号 */
    private Integer seqNo;

    /** 节点开始时间 */
    private OffsetDateTime startedAt;

    /** 节点结束时间 */
    private OffsetDateTime endedAt;

    /** 节点执行耗时（毫秒） */
    private Long durationMs;

    /** 首字响应耗时（毫秒，TTFT） */
    private Long ttftMs;

    /** 调用模型名称 */
    private String modelName;

    /** 使用的提示词版本号 */
    private String promptVersion;

    /** 输入 Token 数 */
    private Long promptTokens;

    /** 输出 Token 数 */
    private Long completionTokens;

    /** 缓存命中 Token 数 */
    private Long cachedTokens;

    /** 总 Token 数 */
    private Long totalTokens;

    /** 预估调用成本 */
    private BigDecimal estimatedCost;

    /** 调用的工具名称 */
    private String toolName;

    /** 是否命中工具调用幂等缓存 */
    private Boolean idempotentHit;

    /** RAG 检索命中片段数 */
    private Integer ragHitCount;

    /** 失败错误码 */
    private String errorCode;

    /** 失败错误信息 */
    private String errorMessage;

    /** 输入载荷快照（JSONB） */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String inputPayload;

    /** 输出载荷快照（JSONB） */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String outputPayload;

    /** 扩展元数据（JSONB） */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String metadata;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
