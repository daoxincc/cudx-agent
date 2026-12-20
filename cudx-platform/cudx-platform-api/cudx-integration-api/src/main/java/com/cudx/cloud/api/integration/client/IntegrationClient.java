package com.cudx.cloud.api.integration.client;

import com.cudx.cloud.api.integration.dto.IntegrationEndpointSummary;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeResponse;
import com.cudx.cloud.common.api.R;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

import java.util.List;

/**
 * 外部接口集成中心声明式内部调用客户端（基于 Spring HTTP Interface）。
 */
@HttpExchange("http://cudx-integration-service/api/v1/integration/internal")
public interface IntegrationClient {

    /**
     * 通过接口编码代理调用外部接口（自动处理鉴权、协议适配与调用日志落库）。
     *
     * @param request 调用请求
     * @return 统一调用响应
     */
    @PostExchange("/invoke")
    R<IntegrationInvokeResponse> invoke(@RequestBody IntegrationInvokeRequest request);

    /**
     * 查询当前租户所有启用状态的外部接口摘要列表（供设计器下拉选择）。
     *
     * @param tenantId 租户 ID
     * @return 启用中的外部接口摘要列表
     */
    @GetExchange("/endpoints")
    R<List<IntegrationEndpointSummary>> listEnabledEndpoints(@RequestParam("tenantId") String tenantId);
}
