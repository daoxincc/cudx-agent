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

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 所属租户 ID */
    private String tenantId;

    /** 用户 ID */
    private UUID userId;

    /** 组织机构 ID */
    private UUID orgId;

    /** 角色编码 */
    private String roleCode;

    /** 岗位头衔 */
    private String positionTitle;

    /** 是否主任职记录 */
    @TableField("is_primary")
    private Boolean primary;

    /** 任职状态：ACTIVE / DISABLED */
    private String status;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    /** 最后更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
