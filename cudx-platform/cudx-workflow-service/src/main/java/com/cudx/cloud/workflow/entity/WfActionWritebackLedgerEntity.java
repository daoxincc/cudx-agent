package com.cudx.cloud.workflow.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.cudx.cloud.workflow.mapper.typehandler.PgJsonbStringTypeHandler;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 受控动作本地回写防重账本实体，对应 {@code workflow_center.wf_action_writeback_ledger}。
 */
@Data
@TableName(value = "workflow_center.wf_action_writeback_ledger", autoResultMap = true)
public class WfActionWritebackLedgerEntity {

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 所属租户 ID */
    private String tenantId;

    /** 本地回写幂等防重键（租户内唯一） */
    private String dedupKey;

    /** 关联的受控外部动作 ID */
    private UUID actionId;

    /** 关联的流程实例 ID */
    private UUID instanceId;

    /** 外部系统返回的确认回执号 */
    private String externalReceiptId;

    /** 回写载荷快照（JSONB） */
    @TableField(typeHandler = PgJsonbStringTypeHandler.class)
    private String payloadJson;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
