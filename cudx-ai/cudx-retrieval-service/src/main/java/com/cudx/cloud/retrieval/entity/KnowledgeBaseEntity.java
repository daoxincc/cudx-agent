package com.cudx.cloud.retrieval.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 知识库实体类，对应表 {@code retrieval.knowledge_base}。
 */
@Data
@TableName("retrieval.knowledge_base")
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
    /** 可见范围（ORG / TENANT / PRIVATE） */
    private String visibilityScope;
    /** 切块策略（RECURSIVE / MARKDOWN / PARAGRAPH / FIXED） */
    private String chunkStrategy;
    /** 自定义切块分隔符（仅 PARAGRAPH 策略可选） */
    private String chunkDelimiter;
    /** 默认切片字符数 */
    private Integer chunkSize;
    /** 相邻切片重叠字符数 */
    private Integer chunkOverlap;
    /** 创建时间 */
    private OffsetDateTime createdAt;
    /** 更新时间 */
    private OffsetDateTime updatedAt;
}
