package com.cudx.cloud.integration.service;

import com.cudx.cloud.api.integration.dto.IntegrationEndpointSummary;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeResponse;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.integration.dto.EndpointDebugRequest;
import com.cudx.cloud.integration.dto.IntegrationEndpointQuery;
import com.cudx.cloud.integration.dto.IntegrationEndpointSaveRequest;
import com.cudx.cloud.integration.dto.IntegrationLogQuery;
import com.cudx.cloud.integration.dto.IntegrationSystemSaveRequest;
import com.cudx.cloud.integration.dto.IntegrationSystemVO;
import com.cudx.cloud.integration.entity.IntEndpointEntity;
import com.cudx.cloud.integration.entity.IntInvokeLogEntity;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 外部接口管理与多协议集成中心核心服务接口。
 */
public interface IntegrationService {

    /** 查询外部系统连接器列表 */
    List<IntegrationSystemVO> listSystems(UserContext user, String keyword);

    /** 创建外部系统连接器 */
    IntegrationSystemVO createSystem(UserContext user, IntegrationSystemSaveRequest req);

    /** 更新外部系统连接器 */
    IntegrationSystemVO updateSystem(UserContext user, UUID id, IntegrationSystemSaveRequest req);

    /** 逻辑删除外部系统连接器 */
    void deleteSystem(UserContext user, UUID id);

    /** 测试外部系统连通性与鉴权（如 OAuth2 获取 Token） */
    Map<String, Object> testSystemConnection(UserContext user, UUID id);

    /** 分页查询指定系统（或全部）的外部接口定义 */
    PageResult<IntEndpointEntity> pageEndpoints(UserContext user, IntegrationEndpointQuery query);

    /** 查询当前租户所有启用中的外部接口摘要（供工作流/定时任务下拉选择） */
    List<IntegrationEndpointSummary> listEnabledEndpoints(String tenantId);

    /** 创建外部接口定义 */
    IntEndpointEntity createEndpoint(UserContext user, IntegrationEndpointSaveRequest req);

    /** 更新外部接口定义 */
    IntEndpointEntity updateEndpoint(UserContext user, UUID id, IntegrationEndpointSaveRequest req);

    /** 逻辑删除外部接口定义 */
    void deleteEndpoint(UserContext user, UUID id);

    /** 在线调试外部接口 */
    IntegrationInvokeResponse debugEndpoint(UserContext user, UUID endpointId, EndpointDebugRequest req);

    /** 内部微服务代理调用外部接口 */
    IntegrationInvokeResponse invoke(IntegrationInvokeRequest request, String operator);

    /** 分页查询外部接口调用审计日志 */
    PageResult<IntInvokeLogEntity> pageLogs(UserContext user, IntegrationLogQuery query);

    /** 按原参数一键重放历史调用记录 */
    IntegrationInvokeResponse retryLog(UserContext user, UUID logId);
}
