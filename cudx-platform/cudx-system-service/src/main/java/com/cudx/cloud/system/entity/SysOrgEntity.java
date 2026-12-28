package com.cudx.cloud.system.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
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
 * 组织机构实体类，对应表 {@code system_admin.sys_org}。
 * <p>
 * {@code parentIds} 记录从第一级根节点到当前节点直接父级的有序 ID 路径（逗号分隔），
 * 顶级节点为空字符串 {@code ""}。
 */
@Data
@TableName("system_admin.sys_org")
public class SysOrgEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;

    private String tenantId;

    private String orgCode;

    private String orgName;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private UUID parentId;

    /** 从第一级到直接父级的路径（逗号分隔 UUID，顶级为空串） */
    private String parentIds;

    /** 负责人用户 ID */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private UUID leaderId;

    private String phone;

    private String email;

    private Integer sortOrder;

    private String status;

    private String remark;

    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
