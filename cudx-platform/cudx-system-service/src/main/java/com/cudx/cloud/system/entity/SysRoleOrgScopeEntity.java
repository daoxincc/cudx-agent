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
 * 角色自定义数据权限组织关联实体类，对应表 {@code system_admin.sys_role_org_scope}。
 */
@Data
@TableName("system_admin.sys_role_org_scope")
public class SysRoleOrgScopeEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;
    private String tenantId;
    private String roleCode;
    private UUID orgId;
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
