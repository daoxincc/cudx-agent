package com.cudx.cloud.system.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 角色-Agent 技能授权白名单实体类，对应表 {@code system_admin.sys_role_skill_grant}。
 */
@Data
@TableName("system_admin.sys_role_skill_grant")
public class SysRoleSkillGrantEntity {

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 所属租户 ID */
    private String tenantId;

    /** 角色编码 */
    private String roleCode;

    /** 授权的 Agent 技能名称 */
    private String skillName;

    /** 授权操作人 */
    @TableField(fill = FieldFill.INSERT)
    private String createdBy;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
