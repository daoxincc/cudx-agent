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
 * 单条 Query 评测明细与 Top-20 候选归因快照实体类，对应表 {@code retrieval.rag_eval_result}。
 */
@Data
@TableName(value = "retrieval.rag_eval_result", autoResultMap = true)
public class RagEvalResultEntity {

    /** 明细主键 ID */
    @TableId(type = IdType.INPUT)
    private UUID id;
    /** 租户 ID */
    private String tenantId;
    /** 所属实验批次 ID */
    private UUID runId;
    /** 所属评测集 ID */
    private UUID datasetId;
    /** 所属评测 Query ID */
    private UUID queryId;
    /** 评测问句文本快照 */
    private String queryText;
    /** 是否域外拒答题 */
    @TableField("is_ood")
    private Boolean ood;
    /** 标注正例文档 ID 列表（JSONB） */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String goldDocIds;
    /** 标注正例文档名列表（JSONB） */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String goldDocNames;
    /** Hit@1 得分 */
    @TableField("hit_at_1")
    private Double hitAt1;
    /** Hit@5 得分 */
    @TableField("hit_at_5")
    private Double hitAt5;
    /** Recall@10 得分 */
    @TableField("recall_at_10")
    private Double recallAt10;
    /** MRR@10 得分 */
    @TableField("mrr_at_10")
    private Double mrrAt10;
    /** NDCG@10 得分 */
    @TableField("ndcg_at_10")
    private Double ndcgAt10;
    /** 域外题是否成功拒答（常规题为 null） */
    private Boolean oodRejected;
    /** 检索总耗时（毫秒） */
    private Long latencyMs;
    /** 系统自动归因分类（对应 {@link com.cudx.cloud.retrieval.enums.EvalErrorType}） */
    private String autoErrorType;
    /** 人工复核归因分类 */
    private String humanErrorType;
    /** 人工复核备注 */
    private String humanNote;
    /** 是否已完成人工复核 */
    private Boolean reviewed;
    /** 路由与分阶段耗时指标（JSONB） */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String routeMetrics;
    /** Gold 正例全链路阶段追踪列表（JSONB） */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String goldTrace;
    /** Top-20 候选全链路打分与标注快照（JSONB） */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String topCandidates;
    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
    /** 更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
