package com.cudx.cloud.admin.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * AI Token 逐笔消耗明细流水实体，对应 {@code platform_admin.ai_token_usage_log}。
 */
@Data
@TableName("platform_admin.ai_token_usage_log")
public class AiTokenUsageLogEntity {

    /** 流水记录主键 ID */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 租户 ID */
    private String tenantId;
    /** 使用场景（对话 / 工作流等） */
    private String usageScene;
    /** 成本归属组织 ID */
    private UUID costOrgId;
    /** 成本归属组织名称 */
    private String costOrgName;
    /** 调用用户 ID */
    private String userId;
    /** 调用用户名 */
    private String username;
    /** 业务类型（如 AGENT / WORKFLOW 等） */
    private String bizType;
    /** 业务对象 ID */
    private String bizId;
    /** 业务对象名称 */
    private String bizName;
    /** 执行运行 ID */
    private String runId;
    /** 链路追踪 ID */
    private String traceId;
    /** 模型定义 ID */
    private UUID modelDefinitionId;
    /** 实际调用模型名称 */
    private String modelName;
    /** 模型供应商协议类型 */
    private String providerType;
    /** 输入 Token 数 */
    private Long promptTokens;
    /** 输出 Token 数 */
    private Long completionTokens;
    /** 命中缓存 Token 数 */
    private Long cachedTokens;
    /** 总 Token 数 */
    private Long totalTokens;
    /** 预估费用 */
    private BigDecimal estimatedCost;
    /** 调用耗时（毫秒） */
    private Long latencyMs;
    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
