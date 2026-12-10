package com.cudx.cloud.system.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 用户-角色关联实体类，对应表 {@code system_admin.sys_user_role}。
 */
@Data
@TableName("system_admin.sys_user_role")
public class SysUserRoleEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;
    private String tenantId;
    private UUID userId;
    private String roleCode;
    private OffsetDateTime createdAt;
}
