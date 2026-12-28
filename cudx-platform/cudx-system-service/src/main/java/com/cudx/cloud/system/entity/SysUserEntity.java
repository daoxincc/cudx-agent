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
 * 系统用户实体类，对应表 {@code system_admin.sys_user}。
 */
@Data
@TableName("system_admin.sys_user")
public class SysUserEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;
    private String tenantId;
    private String username;
    private String passwordHash;
    private String nickname;
    private String email;
    private String status;
    private UUID lastActiveOrgId;
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
