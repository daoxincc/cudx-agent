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
 * 受控动作本地回写防重账本实体，对应 {@code workflow_center.wf_action_writeback_ledger}。
 */
@Data
@TableName(value = "workflow_center.wf_action_writeback_ledger", autoResultMap = true)
public class WfActionWritebackLedgerEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;
    private String tenantId;
    private String dedupKey;
    private UUID actionId;
    private UUID instanceId;
    private String externalReceiptId;

    @TableField(typeHandler = PgJsonbStringTypeHandler.class)
    private String payloadJson;

    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
