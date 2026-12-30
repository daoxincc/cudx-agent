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

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 权限标识编码（全局唯一，如 menu:system:users、sys:user:create） */
    private String permCode;

    /** 权限名称（默认语言） */
    private String permName;

    /** 多语言名称标签（JSONB，如 {"en-US": "..."}） */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String i18nLabels;

    /** 权限类型：DIR / MENU / BUTTON */
    private String permType;

    /** 上级权限编码（顶级目录为空串） */
    private String parentCode;

    /** 前端路由路径 */
    private String routePath;

    /** 前端视图组件名 */
    private String component;

    /** 链接打开方式：INTERNAL / IFRAME / EXTERNAL */
    private String linkType;

    /** 外链或内嵌页面地址 */
    private String linkUrl;

    /** 菜单图标标识 */
    private String icon;

    /** 是否在侧边栏菜单中可见 */
    private Boolean visible;

    /** 状态：ACTIVE / DISABLED */
    private String status;

    /** 排序号（升序） */
    private Integer sortOrder;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
