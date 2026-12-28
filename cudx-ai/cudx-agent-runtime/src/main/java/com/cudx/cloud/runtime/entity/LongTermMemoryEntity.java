package com.cudx.cloud.runtime.entity;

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
 * 长期语义记忆实体类，对应表 {@code agent_runtime.long_term_memory}。
 */
@Data
@TableName("agent_runtime.long_term_memory")
public class LongTermMemoryEntity {

    /** 记忆主键 ID */
    @TableId(type = IdType.INPUT)
    private UUID id;
    /** 租户 ID */
    private String tenantId;
    /** 归属用户 ID */
    private String userId;
    /** 关联 Agent 应用标识（默认 default_agent） */
    private String agentId;
    /** 记忆作用域（USER / WORKSPACE / SESSION） */
    private String scope;
    /** 记忆类别（PROFILE / FACT / EPISODIC） */
    private String category;
    /** 记忆正文内容 */
    private String content;
    /** 重要度权重（0~1） */
    private Float importance;
    /** 来源会话 ID */
    private UUID sourceSessionId;
    /** 被召回次数 */
    private Integer accessCount;
    /** 最近召回时间 */
    private OffsetDateTime lastAccessedAt;
    /** 过期时间（为空表示长期有效） */
    private OffsetDateTime expiresAt;
    /** 状态（ACTIVE / DELETED） */
    private String status;
    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
    /** 更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
