package com.cudx.cloud.system.entity;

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
 * 角色-菜单/按钮权限关联实体类，对应表 {@code system_admin.sys_role_permission}。
 */
@Data
@TableName("system_admin.sys_role_permission")
public class SysRolePermissionEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;
    private String tenantId;
    private String roleCode;
    private String permCode;
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
