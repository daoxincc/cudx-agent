package com.cudx.cloud.retrieval.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * RAG 评测集实体类，对应表 {@code retrieval.rag_eval_dataset}。
 */
@Data
@TableName(value = "retrieval.rag_eval_dataset", autoResultMap = true)
public class RagEvalDatasetEntity {

    /** 评测集主键 ID */
    @TableId(type = IdType.INPUT)
    private UUID id;
    /** 租户 ID */
    private String tenantId;
    /** 归属组织 ID */
    private UUID orgId;
    /** 创建人用户 ID */
    private String userId;
    /** 关联知识库 ID */
    private UUID kbId;
    /** 评测集名称 */
    private String name;
    /** 评测集说明 */
    private String description;
    /** 评测集 Query 总条数 */
    private Integer queryCount;
    /** 域外拒答题条数 */
    private Integer oodCount;
    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
    /** 更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
