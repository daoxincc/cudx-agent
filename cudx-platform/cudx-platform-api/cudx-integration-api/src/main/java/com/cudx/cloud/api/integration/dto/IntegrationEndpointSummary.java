package com.cudx.cloud.api.integration.dto;

import com.cudx.cloud.api.integration.enums.IntegrationProtocol;

import java.util.List;
import java.util.UUID;

/**
 * 外部接口摘要信息（供工作流设计器、定时任务、Agent 应用工具绑定等下游模块消费）。
 *
 * @param id           接口 ID
 * @param systemId     所属外部系统 ID
 * @param systemCode   所属外部系统编码
 * @param systemName   所属外部系统名称
 * @param endpointCode 接口编码
 * @param endpointName 接口名称
 * @param protocol     协议类型（REST / SOAP_1_1 / SOAP_1_2）
 * @param httpMethod   HTTP 方法
 * @param path         相对路径
 * @param description  接口业务用途说明
 * @param paramNames   从路径、Query、Header、Body 模板中自动提取的占位符参数名称列表
 */
public record IntegrationEndpointSummary(
        UUID id,
        UUID systemId,
        String systemCode,
        String systemName,
        String endpointCode,
        String endpointName,
        IntegrationProtocol protocol,
        String httpMethod,
        String path,
        String description,
        List<String> paramNames
) {
    /**
     * 规范化紧凑构造，确保描述和参数列表不为 null。
     */
    public IntegrationEndpointSummary {
        description = description != null ? description : "";
        paramNames = paramNames != null ? List.copyOf(paramNames) : List.of();
    }
}
