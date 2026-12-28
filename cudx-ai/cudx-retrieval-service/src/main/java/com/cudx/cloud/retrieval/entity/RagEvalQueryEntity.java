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
 * RAG 评测集 Query 标注条目实体类，对应表 {@code retrieval.rag_eval_query}。
 */
@Data
@TableName(value = "retrieval.rag_eval_query", autoResultMap = true)
public class RagEvalQueryEntity {

    /** 主键 ID */
    @TableId(type = IdType.INPUT)
    private UUID id;
    /** 租户 ID */
    private String tenantId;
    /** 所属评测集 ID */
    private UUID datasetId;
    /** 评测问句文本 */
    private String queryText;
    /** 是否域外拒答题 */
    @TableField("is_ood")
    private Boolean ood;
    /** 标注正例文档 ID 列表（JSONB 数组） */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String goldDocIds;
    /** 标注正例文档名称列表（JSONB 数组） */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String goldDocNames;
    /** 标注正例切片 ID 列表（JSONB 数组） */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String goldChunkIds;
    /** 自定义分类标签列表（JSONB 数组） */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String tags;
    /** 备注说明 */
    private String remark;
    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
    /** 更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
