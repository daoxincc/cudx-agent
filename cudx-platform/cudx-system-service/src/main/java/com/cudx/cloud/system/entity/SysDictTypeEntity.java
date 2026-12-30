package com.cudx.cloud.system.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 系统字典类型实体，对应表 {@code system_admin.sys_dict_type}。
 */
@Data
@TableName("system_admin.sys_dict_type")
public class SysDictTypeEntity {

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 所属租户 ID */
    private String tenantId;

    /** 字典类型编码（租户内唯一） */
    private String dictCode;

    /** 字典类型名称 */
    private String dictName;

    /** 状态：ACTIVE / DISABLED */
    private String status;

    /** 是否系统内置字典（内置字典禁止删除） */
    private Boolean systemBuiltIn;

    /** 备注说明 */
    private String remark;

    /** 创建人 */
    @TableField(fill = FieldFill.INSERT)
    private String createdBy;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    /** 最后更新人 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private String updatedBy;

    /** 最后更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;

    /** 逻辑删除标志 */
    @TableLogic(value = "false", delval = "true")
    private Boolean deleted;
}
