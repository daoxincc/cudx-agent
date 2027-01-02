package com.cudx.cloud.workflow.controller;

import com.cudx.cloud.api.integration.dto.IntegrationEndpointSummary;
import com.cudx.cloud.api.workflow.listener.WorkflowListenerHandlerMeta;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.workflow.dto.ListenerLogReconcileRequest;
import com.cudx.cloud.workflow.listener.WorkflowListenerDispatcher;
import com.cudx.cloud.workflow.entity.WfListenerLogEntity;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * 工作流业务监听器元数据发现与监控日志管理控制器。
 */
@Tag(name = "工作流业务监听")
@RestController
@RequestMapping("/workflow/listeners")
public class WorkflowListenerController {

    private final WorkflowListenerDispatcher dispatcher;

    public WorkflowListenerController(WorkflowListenerDispatcher dispatcher) {
        this.dispatcher = dispatcher;
    }

    @Operation(summary = "查询注册中心可用业务微服务列表")
    @GetMapping("/services")
    @RequirePermission("menu:workflow:definitions")
    public R<List<String>> listServices() {
        return R.ok(dispatcher.listRegisteredServices());
    }

    @Operation(summary = "查询指定业务微服务注册的 @WorkflowListener 列表")
    @GetMapping("/services/{serviceName}/handlers")
    @RequirePermission("menu:workflow:definitions")
    public R<List<WorkflowListenerHandlerMeta>> listServiceHandlers(@PathVariable String serviceName) {
        return R.ok(dispatcher.listServiceHandlers(serviceName));
    }

    @Operation(summary = "查询外部接口集成中心已启用的外部接口列表")
    @GetMapping("/integration-endpoints")
    @RequirePermission("menu:workflow:definitions")
    public R<List<IntegrationEndpointSummary>> listIntegrationEndpoints() {
        UserContext user = requireUser();
        return R.ok(dispatcher.listIntegrationEndpoints(user.tenantId()));
    }

    @Operation(summary = "查询指定流程实例的业务监听执行日志（仅流程监控查看）")
    @GetMapping("/logs")
    @RequirePermission("menu:workflow:instances")
    public R<List<WfListenerLogEntity>> listLogs(@RequestParam UUID instanceId) {
        UserContext user = requireUser();
        return R.ok(dispatcher.listLogsByInstance(user.tenantId(), instanceId));
    }

    @Operation(summary = "重试失败的业务监听执行记录")
    @PostMapping("/logs/{logId}/retry")
    @RequirePermission("menu:workflow:instances")
    public R<WfListenerLogEntity> retryLog(@PathVariable UUID logId) {
        UserContext user = requireUser();
        return R.ok(dispatcher.retryLog(user.tenantId(), logId));
    }

    @Operation(summary = "人工核实对账结果未确认（IN_PROGRESS）的业务监听执行记录")
    @PostMapping("/logs/{logId}/reconcile")
    @RequirePermission("workflow:action:reconcile")
    public R<WfListenerLogEntity> reconcileLog(
            @PathVariable UUID logId,
            @RequestBody ListenerLogReconcileRequest request
    ) {
        UserContext user = requireUser();
        return R.ok(dispatcher.reconcileInProgressLog(user.tenantId(), logId, request));
    }

    /**
     * 获取当前请求的用户上下文，缺失时抛出异常。
     *
     * @return 当前用户上下文
     */
    private UserContext requireUser() {
        UserContext user = UserContextHolder.get();
        if (user == null) {
            // 未获取到登录上下文
            throw BusinessException.of(WorkflowErrorCode.LOGIN_CONTEXT_MISSING);
        }
        return user;
    }
}
