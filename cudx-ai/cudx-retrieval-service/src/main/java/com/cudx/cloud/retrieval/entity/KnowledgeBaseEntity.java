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
 * 知识库实体类，对应表 {@code retrieval.knowledge_base}。
 */
@Data
@TableName(value = "retrieval.knowledge_base", autoResultMap = true)
public class KnowledgeBaseEntity {

    /** 知识库主键 ID */
    @TableId(type = IdType.INPUT)
    private UUID id;
    /** 租户 ID */
    private String tenantId;
    /** 归属组织 ID */
    private UUID orgId;
    /** 用户 ID */
    private String userId;
    /** 知识库名称 */
    private String name;
    /** 知识库描述 */
    private String description;
    /** 绑定的向量模型 ID */
    private UUID embeddingModelId;
    /** 绑定的精排模型 ID */
    private UUID rerankModelId;
    /** 自动探测或绑定的向量维度（用于命中局部 HNSW 索引与多库异构分组） */
    private Integer embeddingDim;
    /** 可见范围（ORG / TENANT / PRIVATE） */
    private String visibilityScope;
    /** 切块策略（RECURSIVE / MARKDOWN / PARAGRAPH / FIXED / PARENT_CHILD） */
    private String chunkStrategy;
    /** 自定义切块分隔符（仅 PARAGRAPH 策略可选） */
    private String chunkDelimiter;
    /** 默认切片字符数 */
    private Integer chunkSize;
    /** 相邻切片重叠字符数 */
    private Integer chunkOverlap;
    /** 摄取配置 JSONB（解析模式、上下文前缀、表头保护等） */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String ingestionConfig;
    /** 检索配置 JSONB（语义/词法权重、相关性阈值、邻接窗口、默认精排开关等） */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String retrievalConfig;
    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
    /** 更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
