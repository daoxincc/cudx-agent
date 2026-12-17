package com.cudx.cloud.workflow.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.cudx.cloud.workflow.config.PgJsonbStringTypeHandler;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 流程定义发布版本快照实体，对应 {@code workflow_center.wf_definition_version}。
 */
@Data
@TableName(value = "workflow_center.wf_definition_version", autoResultMap = true)
public class WfDefinitionVersionEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;
    private String tenantId;
    private UUID definitionId;
    private Integer version;

    @TableField(typeHandler = PgJsonbStringTypeHandler.class)
    private String graphJson;

    @TableField(typeHandler = PgJsonbStringTypeHandler.class)
    private String formSchema;

    private String publishedBy;
    private OffsetDateTime publishedAt;
}
