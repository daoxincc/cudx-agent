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
 * 试点业务单据状态回写表实体，对应 {@code workflow_center.wf_biz_document_status}（Wave 1 G2）。
 * <p>
 * 与 Outbox 防重账本在同一数据库事务内原子落盘，记录外部系统确认生效后的本地业务单据状态、
 * 最新受控动作 ID、外部回执号及版本快照，供业务查询与对账核验。
 */
@Data
@TableName(value = "workflow_center.wf_biz_document_status", autoResultMap = true)
public class WfBizDocumentStatusEntity {

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 所属租户 ID */
    private String tenantId;

    /** 所属组织机构 ID */
    private UUID orgId;

    /** 业务对象类型（如 ORDER） */
    private String bizObjectType;

    /** 业务对象唯一标识 */
    private String bizObjectId;

    /** 业务对象版本号 */
    private String bizObjectVersion;

    /** 业务单据当前确认状态（如 CONFIRMED_EFFECTIVE） */
    private String businessStatus;

    /** 最近一次更新该单据的流程实例 ID */
    private UUID lastInstanceId;

    /** 最近一次生效的受控动作 ID */
    private UUID lastActionId;

    /** 最近一次生效的受控动作编码 */
    private String lastActionCode;

    /** 最近一次外部系统确认回执号 */
    private String lastExternalReceiptId;

    /** 最近一次回写的业务载荷快照（JSONB） */
    @TableField(typeHandler = PgJsonbStringTypeHandler.class)
    private String payloadSnapshot;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    /** 最后更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
