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

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * Prompt 模板主实体类，对应表 {@code platform_admin.prompt_template}。
 */
@Data
@TableName("platform_admin.prompt_template")
public class PromptTemplateEntity {

    /** 模板主键 ID */
    @TableId(type = IdType.INPUT)
    private UUID id;
    /** 租户 ID */
    private String tenantId;
    /** 归属组织 ID */
    private UUID orgId;
    /** 模板唯一编码（租户内唯一） */
    private String code;
    /** 模板名称 */
    private String name;
    /** 业务分类（GENERAL / CODING / RAG / ANALYSIS） */
    private String category;
    /** 模板描述 */
    private String description;
    /** 当前已发布版本 ID */
    private UUID publishedVersionId;
    /** 状态（ACTIVE / ARCHIVED） */
    private String status;
    /** 创建人用户 ID */
    @TableField(fill = FieldFill.INSERT)
    private String createdBy;
    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
    /** 更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
