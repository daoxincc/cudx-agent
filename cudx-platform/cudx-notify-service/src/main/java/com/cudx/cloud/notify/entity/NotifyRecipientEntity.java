package com.cudx.cloud.notify.entity;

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
 * 站内信收件箱关联实体（映射 {@code notify_center.notify_recipient}）。
 */
@Data
@TableName("notify_center.notify_recipient")
public class NotifyRecipientEntity {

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
     * 关联消息主表 ID。
     */
    private UUID messageId;

    /**
     * 接收人用户 ID。
     */
    private String recipientId;

    /**
     * 是否已读（对应数据库列 {@code is_read}）。
     */
    @TableField("is_read")
    private Boolean read;

    /**
     * 已读时间。
     */
    private OffsetDateTime readAt;

    /**
     * 软删除标记。
     */
    private Boolean deleted;

    /**
     * 创建时间。
     */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
