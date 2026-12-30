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

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 所属租户 ID */
    private String tenantId;

    /** 登录用户名（全局唯一） */
    private String username;

    /** 加密后的登录密码哈希 */
    private String passwordHash;

    /** 用户显示昵称 */
    private String nickname;

    /** 电子邮箱 */
    private String email;

    /** 账号状态：ACTIVE / DISABLED */
    private String status;

    /** 上次激活的组织机构 ID（切换组织持久化，重登优先恢复） */
    private UUID lastActiveOrgId;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    /** 最后更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
