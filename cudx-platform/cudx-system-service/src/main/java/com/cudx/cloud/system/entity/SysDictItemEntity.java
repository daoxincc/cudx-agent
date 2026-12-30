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

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 所属租户 ID */
    private String tenantId;

    /** 所属字典类型编码 */
    private String dictCode;

    /** 字典项展示标签（默认语言） */
    private String itemLabel;

    /** 多语言展示标签（JSONB，如 {"en-US": "..."}） */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String i18nLabels;

    /** 字典项编码值 */
    private String itemValue;

    /** Element Plus Tag 样式类型：primary / success / warning / danger / info / '' */
    private String tagType;

    /** 自定义 CSS 样式类名 */
    private String cssClass;

    /** 是否默认选中项 */
    @TableField("is_default")
    @JsonProperty("isDefault")
    private Boolean defaultItem;

    /** 排序号（升序） */
    private Integer sortOrder;

    /** 状态：ACTIVE / DISABLED */
    private String status;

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
