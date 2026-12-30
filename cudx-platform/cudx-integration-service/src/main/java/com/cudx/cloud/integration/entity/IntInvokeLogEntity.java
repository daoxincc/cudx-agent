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

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 租户 ID */
    private String tenantId;

    /** 所属组织 ID */
    private UUID orgId;

    /** 外部系统连接器 ID */
    private UUID systemId;

    /** 外部系统编码 */
    private String systemCode;

    /** 外部接口定义 ID */
    private UUID endpointId;

    /** 外部接口编码 */
    private String endpointCode;

    /** 外部接口名称 */
    private String endpointName;

    /** 调用协议类型（REST / SOAP_1_1 / SOAP_1_2） */
    private String protocol;

    /** 调用来源模块（如 DEBUG / WORKFLOW / AGENT 等） */
    private String callerModule;

    /** 调用来源关联业务 ID */
    private String callerRefId;

    /** 实际请求的完整 URL */
    private String requestUrl;

    /** HTTP 请求方法 */
    private String httpMethod;

    /** 脱敏后的请求头（JSON 字符串） */
    private String requestHeaders;

    /** 实际发送的请求体内容 */
    private String requestBody;

    /** 原始模板渲染入参（JSON 字符串） */
    private String requestParams;

    /** 外部接口返回的 HTTP 状态码 */
    private Integer statusCode;

    /** 外部接口返回的响应体内容 */
    private String responseBody;

    /** 按提取规则解析出的结构化数据（JSON 字符串） */
    private String extractedData;

    /** 本次调用是否成功 */
    private Boolean success;

    /** 调用失败错误信息 */
    private String errorMessage;

    /** 调用总耗时（毫秒） */
    private Long durationMs;

    /** 是否发生过请求参数脱敏（三态：TRUE=已脱敏 / FALSE=未脱敏 / NULL=历史旧日志未知） */
    private Boolean sanitizedFlag;

    /** 原调用是否传入了未持久化的额外请求头（三态：TRUE=含额外头 / FALSE=无额外头 / NULL=历史旧日志未知） */
    private Boolean hasExtraHeaders;

    /** 调用发起人 */
    @TableField(fill = FieldFill.INSERT)
    private String createdBy;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
