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
 * Agent 应用版本多对多资产绑定实体类，对应表 {@code platform_admin.agent_app_version_asset}。
 */
@Data
@TableName("platform_admin.agent_app_version_asset")
public class AgentAppVersionAssetEntity {

    /** 绑定记录主键 ID */
    @TableId(type = IdType.INPUT)
    private UUID id;
    /** 租户 ID */
    private String tenantId;
    /** 所属 Agent 应用 ID */
    private UUID appId;
    /** 所属 Agent 应用版本 ID */
    private UUID versionId;
    /** 资产类型（KB / TOOL / MCP / SKILL） */
    private String assetType;
    /** 资产标识（知识库 UUID / 工具编码 / MCP 标识 / 技能名称） */
    private String assetId;
    /** 排序序号（从 0 递增） */
    private Integer sortOrder;
    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
