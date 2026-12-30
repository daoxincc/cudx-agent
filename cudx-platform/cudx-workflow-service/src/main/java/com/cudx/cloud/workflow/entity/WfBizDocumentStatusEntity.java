package com.cudx.cloud.workflow.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.cudx.cloud.workflow.config.PgJsonbStringTypeHandler;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 试点业务单据状态回写表实体，对应 {@code workflow_center.wf_biz_document_status}（Wave 1 G2）。
 * <p>
 * 与 Outbox 防重账本在同一数据库事务内原子落盘，记录外部系统确认生效后的本地业务单据状态、
 * 最新受控动作 ID、外部回执号及版本快照，供业务查询与对账核验。
 */
@Data
@TableName(value = "workflow_center.wf_biz_document_status", autoResultMap = true)
public class WfBizDocumentStatusEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;
    private String tenantId;
    private UUID orgId;
    private String bizObjectType;
    private String bizObjectId;
    private String bizObjectVersion;
    private String businessStatus;
    private UUID lastInstanceId;
    private UUID lastActionId;
    private String lastActionCode;
    private String lastExternalReceiptId;
    @TableField(typeHandler = PgJsonbStringTypeHandler.class)
    private String payloadSnapshot;
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
