package com.cudx.cloud.system.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableName;
import com.cudx.cloud.common.mybatis.handler.PostgresJsonbTypeHandler;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 系统字典数据项实体，对应表 {@code system_admin.sys_dict_item}。
 */
@Data
@TableName(value = "system_admin.sys_dict_item", autoResultMap = true)
public class SysDictItemEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;

    private String tenantId;
    private String dictCode;
    private String itemLabel;
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String i18nLabels;
    private String itemValue;
    /** Element Plus Tag 样式类型：primary / success / warning / danger / info / '' */
    private String tagType;
    private String cssClass;
    @TableField("is_default")
    @JsonProperty("isDefault")
    private Boolean defaultItem;
    private Integer sortOrder;
    /** ACTIVE / DISABLED */
    private String status;
    private String remark;
    @TableField(fill = FieldFill.INSERT)
    private String createdBy;
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private String updatedBy;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;

    @TableLogic(value = "false", delval = "true")
    private Boolean deleted;
}
