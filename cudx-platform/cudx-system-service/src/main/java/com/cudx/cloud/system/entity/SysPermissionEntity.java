package com.cudx.cloud.system.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableName;
import com.cudx.cloud.common.mybatis.handler.PostgresJsonbTypeHandler;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 菜单与按钮权限实体类，对应表 {@code system_admin.sys_permission}。
 */
@Data
@TableName(value = "system_admin.sys_permission", autoResultMap = true)
public class SysPermissionEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;
    private String permCode;
    private String permName;
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String i18nLabels;
    private String permType;
    private String parentCode;
    private String routePath;
    private String component;
    private String linkType;
    private String linkUrl;
    private String icon;
    private Boolean visible;
    private String status;
    private Integer sortOrder;
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
