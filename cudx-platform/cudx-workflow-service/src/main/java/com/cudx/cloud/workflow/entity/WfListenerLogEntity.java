package com.cudx.cloud.workflow.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 工作流业务监听器执行审计日志实体。
 */
@Data
@TableName("workflow_center.wf_listener_log")
public class WfListenerLogEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;

    private String tenantId;

    private String eventId;

    private UUID instanceId;

    private String nodeId;

    private String nodeName;

    private String eventType;

    /** SERVICE / INTEGRATION */
    private String targetType;

    private String targetService;

    private String handlerCode;

    private String endpointCode;

    private String execMode;

    private String failurePolicy;

    /** SUCCESS / FAILED */
    private String status;

    private String requestPayload;

    private String responsePayload;

    private String errorMessage;

    private Long durationMs;

    private Integer retryCount;

    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
