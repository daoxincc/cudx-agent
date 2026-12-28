package com.cudx.cloud.audit.entity;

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
 * 数据变更审计实体类，对应表 {@code audit_center.audit_data_change}。
 */
@Data
@TableName("audit_center.audit_data_change")
public class AuditDataChangeEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;

    @TableField(insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private Long seqNo;

    private String tenantId;
    private String bizModule;
    private String bizTable;
    private String bizId;
    private String action;
    private String actorType;
    private String actorId;
    private String actorName;
    private String actorRole;
    private String traceId;
    private String sessionId;
    private String clientIp;
    private String requestUri;
    private String beforeData;
    private String afterData;
    private String executedSql;
    private Integer affectedRows;
    private String reason;
    private String ticketNo;
    private String prevHash;
    private String recordHash;
    private Boolean archived;
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
