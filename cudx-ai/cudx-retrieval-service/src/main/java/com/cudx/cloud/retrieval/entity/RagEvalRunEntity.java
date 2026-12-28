package com.cudx.cloud.retrieval.entity;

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
 * RAG 评测实验运行批次实体类，对应表 {@code retrieval.rag_eval_run}。
 */
@Data
@TableName(value = "retrieval.rag_eval_run", autoResultMap = true)
public class RagEvalRunEntity {

    /** 实验批次主键 ID */
    @TableId(type = IdType.INPUT)
    private UUID id;
    /** 租户 ID */
    private String tenantId;
    /** 归属组织 ID */
    private UUID orgId;
    /** 发起人用户 ID */
    private String userId;
    /** 关联评测集 ID */
    private UUID datasetId;
    /** 关联知识库 ID */
    private UUID kbId;
    /** 实验名称 */
    private String runName;
    /** 运行状态（对应 {@link com.cudx.cloud.retrieval.enums.EvalRunStatus}） */
    private String status;
    /** 总 Query 条数 */
    private Integer totalCount;
    /** 已完成条数 */
    private Integer completedCount;
    /** 采样保存的 Top-N 候选上限 */
    private Integer traceTopN;
    /** 本次实验检索配置快照（JSONB） */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String configSnapshot;
    /** 本轮汇总指标与错因分布（JSONB） */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String summaryMetrics;
    /** 失败错误信息 */
    private String errorMessage;
    /** 开始时间 */
    private OffsetDateTime startedAt;
    /** 结束时间 */
    private OffsetDateTime finishedAt;
    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
    /** 更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
