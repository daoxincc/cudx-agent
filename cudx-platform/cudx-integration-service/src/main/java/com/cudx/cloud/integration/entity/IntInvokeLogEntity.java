package com.cudx.cloud.integration.entity;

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
 * 外部接口出站调用审计日志实体（敏感请求头自动脱敏，支持按原参数一键重放）。
 */
@Data
@TableName("integration_center.int_invoke_log")
public class IntInvokeLogEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;

    private String tenantId;

    private UUID orgId;

    private UUID systemId;

    private String systemCode;

    private UUID endpointId;

    private String endpointCode;

    private String endpointName;

    private String protocol;

    private String callerModule;

    private String callerRefId;

    private String requestUrl;

    private String httpMethod;

    private String requestHeaders;

    private String requestBody;

    private String requestParams;

    private Integer statusCode;

    private String responseBody;

    private String extractedData;

    private Boolean success;

    private String errorMessage;

    private Long durationMs;

    @TableField(fill = FieldFill.INSERT)
    private String createdBy;

    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
