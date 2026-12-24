package com.cudx.cloud.api.audit.client;

import com.cudx.cloud.api.audit.dto.AgentAuditEventRequest;
import com.cudx.cloud.api.audit.dto.DataChangeAuditRequest;
import com.cudx.cloud.api.audit.dto.LoginAuditEventRequest;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

/**
 * 审计中心内部上报声明式 HTTP 客户端（对应 {@code cudx-audit-service} {@code /api/v1/audit/internal} 接口）。
 */
@HttpExchange("http://cudx-audit-service/api/v1/audit/internal")
public interface AuditInternalClient {

    /**
     * 内部异步上报数据变更审计记录。
     *
     * @param payload 数据变更审计请求体
     */
    @PostExchange("/data-changes")
    void recordDataChange(@RequestBody DataChangeAuditRequest payload);

    /**
     * 内部异步上报 Agent 全链路审计事件。
     *
     * @param payload Agent 审计事件请求体
     */
    @PostExchange("/agent-events")
    void recordAgentEvent(@RequestBody AgentAuditEventRequest payload);

    /**
     * 内部异步上报用户登录/登出/切换组织审计事件。
     *
     * @param payload 登录审计事件请求体
     */
    @PostExchange("/login-events")
    void recordLoginEvent(@RequestBody LoginAuditEventRequest payload);
}
