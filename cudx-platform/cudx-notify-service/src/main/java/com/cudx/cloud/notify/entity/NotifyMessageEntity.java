package com.cudx.cloud.notify.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 站内信消息主表实体（映射 {@code notify_center.notify_message}）。
 */
@Data
@TableName("notify_center.notify_message")
public class NotifyMessageEntity {

    /**
     * 主键 ID（UUIDv7）。
     */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /**
     * 租户标识。
     */
    private String tenantId;

    /**
     * 所属组织 ID（可选）。
     */
    private UUID orgId;

    /**
     * 业务幂等事件号（同租户唯一，防重复消费）。
     */
    private String bizEventId;

    /**
     * 消息业务分类。
     */
    private String category;

    /**
     * 消息紧急级别。
     */
    private String level;

    /**
     * 触达渠道。
     */
    private String channel;

    /**
     * 消息标题。
     */
    private String title;

    /**
     * 消息正文内容。
     */
    private String content;

    /**
     * 关联业务类型。
     */
    private String bizType;

    /**
     * 关联业务单据 ID。
     */
    private String bizId;

    /**
     * 前端跳转路由路径。
     */
    private String linkUrl;

    /**
     * 发送人 ID。
     */
    private String senderId;

    /**
     * 发送人名称。
     */
    private String senderName;

    /**
     * 扩展元数据 JSON 字符串。
     */
    private String extraJson;

    /**
     * 创建时间。
     */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
