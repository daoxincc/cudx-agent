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
 * 用户-组织-角色任职关联实体类，对应表 {@code system_admin.sys_user_assignment}。
 */
@Data
@TableName("system_admin.sys_user_assignment")
public class SysUserAssignmentEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;
    private String tenantId;
    private UUID userId;
    private UUID orgId;
    private String roleCode;
    private String positionTitle;
    @TableField("is_primary")
    private Boolean primary;
    private String status;
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
