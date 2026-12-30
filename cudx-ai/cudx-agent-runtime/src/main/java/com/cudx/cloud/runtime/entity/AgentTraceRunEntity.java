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

    /** 轨迹汇总主键 ID */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 关联运行任务 ID */
    private String runId;

    /** 全链路追踪 Trace ID */
    private String traceId;

    /** 租户 ID */
    private String tenantId;

    /** 归属组织 ID */
    private UUID orgId;

    /** 发起用户 ID */
    private String userId;

    /** 发起用户名称 */
    private String username;

    /** 关联会话 ID */
    private String sessionId;

    /** 来源场景（如 CHAT、WORKFLOW 等） */
    private String sourceScene;

    /** 关联 Agent 应用 ID */
    private UUID agentAppId;

    /** Agent 应用编码 */
    private String agentCode;

    /** Agent 应用版本号 */
    private String agentVersion;

    /** 提示词版本号 */
    private String promptVersion;

    /** 主调用模型名称 */
    private String modelName;

    /** 模型供应方类型 */
    private String providerType;

    /** 运行状态（RUNNING / SUCCESS / ERROR / CANCELLED 等） */
    private String status;

    /** 失败错误信息 */
    private String errorMessage;

    /** 是否发生错误 */
    private Boolean hasError;

    /** 是否触发人工审批（HITL） */
    private Boolean hasHitl;

    /** 输入内容预览 */
    private String inputPreview;

    /** 输出内容预览 */
    private String outputPreview;

    /** 首字响应耗时（毫秒，TTFT） */
    private Long ttftMs;

    /** 全链路总耗时（毫秒） */
    private Long totalDurationMs;

    /** 汇总输入 Token 数 */
    private Long promptTokens;

    /** 汇总输出 Token 数 */
    private Long completionTokens;

    /** 汇总缓存命中 Token 数 */
    private Long cachedTokens;

    /** 汇总总 Token 数 */
    private Long totalTokens;

    /** 预估调用成本 */
    private BigDecimal estimatedCost;

    /** 包含的 Span 节点总数 */
    private Integer spanCount;

    /** 工具调用总次数 */
    private Integer toolCallCount;

    /** 工具调用失败次数 */
    private Integer toolErrorCount;

    /** RAG 检索调用次数 */
    private Integer ragCallCount;

    /** RAG 检索命中片段总数 */
    private Integer ragHitCount;

    /** 扩展元数据（JSONB） */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String metadata;

    /** 运行开始时间 */
    private OffsetDateTime startedAt;

    /** 运行结束时间 */
    private OffsetDateTime endedAt;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    /** 更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
