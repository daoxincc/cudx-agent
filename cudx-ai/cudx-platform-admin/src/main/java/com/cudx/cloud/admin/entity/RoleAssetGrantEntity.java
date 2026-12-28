package com.cudx.cloud.admin.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 统一角色资产授权实体类，对应表 {@code platform_admin.role_asset_grant}。
 */
@Data
@TableName("platform_admin.role_asset_grant")
public class RoleAssetGrantEntity {

    /** 授权记录主键 ID */
    @TableId(type = IdType.INPUT)
    private UUID id;
    /** 租户 ID */
    private String tenantId;
    /** 角色编码 */
    private String roleCode;
    /** 资产类型（AGENT / TOOL / MCP / KB / SKILL） */
    private String assetType;
    /** 资产标识（ID 或名称） */
    private String assetId;
    /** 授权创建人用户 ID */
    @TableField(fill = FieldFill.INSERT)
    private String createdBy;
    /** 授权创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
