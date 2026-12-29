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

    /** 是否发生过请求参数脱敏（三态：TRUE=已脱敏 / FALSE=未脱敏 / NULL=历史旧日志未知） */
    private Boolean sanitizedFlag;

    /** 原调用是否传入了未持久化的额外请求头（三态：TRUE=含额外头 / FALSE=无额外头 / NULL=历史旧日志未知） */
    private Boolean hasExtraHeaders;

    @TableField(fill = FieldFill.INSERT)
    private String createdBy;

    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
