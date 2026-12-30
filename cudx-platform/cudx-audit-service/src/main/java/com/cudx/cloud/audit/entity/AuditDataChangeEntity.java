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

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 全局单调递增序列号（用于哈希链排序与防篡改校验） */
    @TableField(insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private Long seqNo;

    /** 租户 ID */
    private String tenantId;

    /** 所属业务模块 */
    private String bizModule;

    /** 变更业务表名 */
    private String bizTable;

    /** 变更业务主键 ID */
    private String bizId;

    /** 数据变更动作（如 INSERT / UPDATE / DELETE） */
    private String action;

    /** 操作者类型（如 USER / AGENT / SYSTEM） */
    private String actorType;

    /** 操作者 ID */
    private String actorId;

    /** 操作者名称 */
    private String actorName;

    /** 操作者角色标识 */
    private String actorRole;

    /** 分布式链路追踪 ID */
    private String traceId;

    /** 关联会话 ID */
    private String sessionId;

    /** 客户端 IP 地址 */
    private String clientIp;

    /** 请求 URI */
    private String requestUri;

    /** 变更前数据快照（JSON 字符串） */
    private String beforeData;

    /** 变更后数据快照（JSON 字符串） */
    private String afterData;

    /** 执行的 SQL 语句 */
    private String executedSql;

    /** SQL 影响行数 */
    private Integer affectedRows;

    /** 变更原因说明 */
    private String reason;

    /** 关联审批单号或工单号 */
    private String ticketNo;

    /** 前一条审计记录的防篡改哈希值 */
    private String prevHash;

    /** 当前审计记录的防篡改哈希值 */
    private String recordHash;

    /** 是否已冷归档 */
    private Boolean archived;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
