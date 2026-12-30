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

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 所属租户 ID */
    private String tenantId;

    /** 组织机构编码（全局唯一） */
    private String orgCode;

    /** 组织机构名称 */
    private String orgName;

    /** 上级组织机构 ID（顶级节点为 null） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private UUID parentId;

    /** 从第一级到直接父级的路径（逗号分隔 UUID，顶级为空串） */
    private String parentIds;

    /** 负责人用户 ID */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private UUID leaderId;

    /** 联系电话 */
    private String phone;

    /** 联系邮箱 */
    private String email;

    /** 排序号（升序） */
    private Integer sortOrder;

    /** 状态：ACTIVE / DISABLED */
    private String status;

    /** 备注说明 */
    private String remark;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    /** 最后更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
