package com.cudx.cloud.system.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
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

    @TableId(type = IdType.INPUT)
    private UUID id;
    private String tenantId;
    private String roleCode;
    private String roleName;
    private String description;
    @TableField("is_admin")
    private Boolean admin;
    private String dataScope;
    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;
}
