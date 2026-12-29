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
 * 流程实例实体，对应 {@code workflow_center.wf_instance}。
 */
@Data
@TableName(value = "workflow_center.wf_instance", autoResultMap = true)
public class WfInstanceEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;
    private String tenantId;
    private UUID orgId;
    private UUID definitionId;
    private Integer version;
    private String flowCode;
    private String flowName;
    private String title;
    private String bizKey;
    private String requestId;
    private String requestDigest;
    private String starterId;
    private String starterName;
    private String status;

    @TableField(typeHandler = PgJsonbStringTypeHandler.class)
    private String currentNodeIds;

    @TableField(typeHandler = PgJsonbStringTypeHandler.class)
    private String formData;

    @TableField(typeHandler = PgJsonbStringTypeHandler.class)
    private String variables;

    @TableField(typeHandler = PgJsonbStringTypeHandler.class)
    private String frozenDependencies;

    private String errorMessage;
    private OffsetDateTime startedAt;
    private OffsetDateTime finishedAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
