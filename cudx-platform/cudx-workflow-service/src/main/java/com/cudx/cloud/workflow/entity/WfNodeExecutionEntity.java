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
 * 节点执行轨迹实体，对应 {@code workflow_center.wf_node_execution}。
 */
@Data
@TableName(value = "workflow_center.wf_node_execution", autoResultMap = true)
public class WfNodeExecutionEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;
    private String tenantId;
    private UUID instanceId;
    private String nodeId;
    private String nodeName;
    private String nodeType;
    private String status;

    @TableField(typeHandler = PgJsonbStringTypeHandler.class)
    private String inputData;

    @TableField(typeHandler = PgJsonbStringTypeHandler.class)
    private String outputData;

    @TableField(typeHandler = PgJsonbStringTypeHandler.class)
    private String tokenUsage;

    private Long durationMs;
    private String errorMessage;
    private OffsetDateTime startedAt;
    private OffsetDateTime finishedAt;
}
