package com.cudx.cloud.workflow.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.cudx.cloud.workflow.mapper.typehandler.PgJsonbStringTypeHandler;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 流程定义发布版本快照实体，对应 {@code workflow_center.wf_definition_version}。
 */
@Data
@TableName(value = "workflow_center.wf_definition_version", autoResultMap = true)
public class WfDefinitionVersionEntity {

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 所属租户 ID */
    private String tenantId;

    /** 所属流程定义 ID */
    private UUID definitionId;

    /** 发布版本号（单流程内递增唯一） */
    private Integer version;

    /** 发布时固化的 DAG 流程图快照（JSONB） */
    @TableField(typeHandler = PgJsonbStringTypeHandler.class)
    private String graphJson;

    /** 发布时固化的表单结构快照（JSONB） */
    @TableField(typeHandler = PgJsonbStringTypeHandler.class)
    private String formSchema;

    /** 发布人 */
    private String publishedBy;

    /** 发布时间 */
    private OffsetDateTime publishedAt;
}
