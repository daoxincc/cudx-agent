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
 * 企业级 Agent 应用主实体类，对应表 {@code platform_admin.agent_app}。
 */
@Data
@TableName("platform_admin.agent_app")
public class AgentAppEntity {

    /** 应用主键 ID */
    @TableId(type = IdType.INPUT)
    private UUID id;
    /** 租户 ID */
    private String tenantId;
    /** 归属组织 ID */
    private UUID orgId;
    /** 应用唯一编码（租户内唯一） */
    private String appCode;
    /** 应用名称 */
    private String name;
    /** 图标标识 */
    private String icon;
    /** 应用描述 */
    private String description;
    /** 执行模式（REACT / GRAPH / MULTI_AGENT） */
    private String mode;
    /** 可见范围（PRIVATE / ORG / TENANT） */
    private String visibility;
    /** 当前已发布版本 ID */
    private UUID publishedVersionId;
    /** 应用状态（ACTIVE / DISABLED） */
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
