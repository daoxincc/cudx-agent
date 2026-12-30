package com.cudx.cloud.system.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 系统角色实体类，对应表 {@code system_admin.sys_role}。
 */
@Data
@TableName("system_admin.sys_role")
public class SysRoleEntity {

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 所属租户 ID */
    private String tenantId;

    /** 角色编码（全局唯一） */
    private String roleCode;

    /** 角色名称 */
    private String roleName;

    /** 角色描述 */
    private String description;

    /** 是否超级管理员角色 */
    @TableField("is_admin")
    private Boolean admin;

    /** 数据权限范围：ALL / CUSTOM / ORG_AND_CHILD / ORG / SELF */
    private String dataScope;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    /** 最后更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
