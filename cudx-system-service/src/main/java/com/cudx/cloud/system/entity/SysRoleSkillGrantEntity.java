package com.cudx.cloud.system.entity;

import com.baomidou.mybatisplus.annotation.IdType;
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

    @TableId(type = IdType.INPUT)
    private UUID id;
    private String tenantId;
    private String roleCode;
    private String skillName;
    private String grantedBy;
    private OffsetDateTime createdAt;
}
