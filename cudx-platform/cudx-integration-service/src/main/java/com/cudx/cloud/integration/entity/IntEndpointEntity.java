package com.cudx.cloud.integration.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 外部接口定义实体（支持 REST / SOAP 1.1 / SOAP 1.2 协议模板与结果提取规则）。
 */
@Data
@TableName("integration_center.int_endpoint")
public class IntEndpointEntity {

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 租户 ID */
    private String tenantId;

    /** 所属组织 ID */
    private UUID orgId;

    /** 所属外部系统连接器 ID */
    private UUID systemId;

    /** 接口唯一编码 */
    private String endpointCode;

    /** 接口显示名称 */
    private String endpointName;

    /** 协议类型：REST / SOAP_1_1 / SOAP_1_2 */
    private String protocol;

    /** HTTP 方法：GET / POST / PUT / DELETE（SOAP 固定 POST） */
    private String httpMethod;

    /** 相对路径（支持 {{param}} 模板插值） */
    private String path;

    /** SOAP 1.1 / 1.2 的 SOAPAction 请求头 */
    private String soapAction;

    /** 自定义 Content-Type（留空时按协议自动填充） */
    private String contentType;

    /** 请求头模板 JSON 对象 */
    private String headersTemplate;

    /** Query 参数模板 JSON 对象 */
    private String queryTemplate;

    /** 请求体模板（REST 为 JSON 模板，SOAP 为 XML 信封模板） */
    private String bodyTemplate;

    /** 成功判定规则 JSON（如 {"path":"code","equals":"0"} 或空表示 HTTP 2xx） */
    private String successRule;

    /** 字段提取映射 JSON（如 {"orderNo":"data.orderNo"} 或 SOAP XPath 映射） */
    private String extractRules;

    /** 接口级超时毫秒（0 表示继承所属系统超时） */
    private Integer timeoutMs;

    /** 接口功能描述 */
    private String description;

    /** 接口启停状态（ENABLED / DISABLED） */
    private String status;

    /** 是否为受控外部写动作端点（为 true 时仅允许携带合法 HMAC 凭据的受控动作入口调用） */
    private Boolean controlledWriteAction;

    /** 创建人 */
    @TableField(fill = FieldFill.INSERT)
    private String createdBy;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    /** 最近更新人 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private String updatedBy;

    /** 最近更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;

    /** 逻辑删除标记 */
    @TableLogic(value = "false", delval = "true")
    private Boolean deleted;
}
