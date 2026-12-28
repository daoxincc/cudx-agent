package com.cudx.cloud.workflow.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableName;
import com.cudx.cloud.workflow.config.PgJsonbStringTypeHandler;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 流程定义主表实体，对应 {@code workflow_center.wf_definition}。
 */
@Data
@TableName(value = "workflow_center.wf_definition", autoResultMap = true)
public class WfDefinitionEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;
    private String tenantId;
    private UUID orgId;
    private UUID costOrgId;
    private String flowCode;
    private String flowName;
    private String category;
    private String icon;
    private String description;
    private Integer currentVersion;

    @TableField(typeHandler = PgJsonbStringTypeHandler.class)
    private String draftGraph;

    @TableField(typeHandler = PgJsonbStringTypeHandler.class)
    private String draftForm;

    private String status;
    @TableField(fill = FieldFill.INSERT)
    private String createdBy;
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private String updatedBy;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
    private Boolean deleted;
}
