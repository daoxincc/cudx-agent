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
 * 节点执行轨迹实体，对应 {@code workflow_center.wf_node_execution}。
 */
@Data
@TableName(value = "workflow_center.wf_node_execution", autoResultMap = true)
public class WfNodeExecutionEntity {

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 所属租户 ID */
    private String tenantId;

    /** 关联的流程实例 ID */
    private UUID instanceId;

    /** 流程图节点 ID */
    private String nodeId;

    /** 流程图节点名称 */
    private String nodeName;

    /** 节点类型：START / END / APPROVAL / CONDITION / AI_LLM 等 */
    private String nodeType;

    /** 节点执行状态：RUNNING / WAITING / COMPLETED / REJECTED / FAILED / CANCELLED */
    private String status;

    /** 节点输入数据快照（JSONB） */
    @TableField(typeHandler = PgJsonbStringTypeHandler.class)
    private String inputData;

    /** 节点输出数据快照（JSONB） */
    @TableField(typeHandler = PgJsonbStringTypeHandler.class)
    private String outputData;

    /** AI 节点 Token 消耗统计（JSONB） */
    @TableField(typeHandler = PgJsonbStringTypeHandler.class)
    private String tokenUsage;

    /** 节点执行耗时（毫秒） */
    private Long durationMs;

    /** 节点执行错误信息 */
    private String errorMessage;

    /** 节点开始执行时间 */
    private OffsetDateTime startedAt;

    /** 节点结束执行时间 */
    private OffsetDateTime finishedAt;
}
