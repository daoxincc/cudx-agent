package com.cudx.cloud.api.workflow.ai;

import com.cudx.cloud.common.api.R;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

/**
 * 工作流引擎查询试点当前唯一生效发布包与上报 Trace 回执的平台侧最小内部客户端契约（Wave 1 G3）。
 * <p>
 * 由平台工作流契约模块（{@code cudx-workflow-api}）定义，由控制面（{@code cudx-platform-admin}）提供实现，
 * 避免 {@code cudx-platform} 反向依赖 {@code cudx-ai-api}。
 */
@HttpExchange("http://cudx-platform-admin/api/v1/admin/internal/release-bundles")
public interface WorkflowReleaseBundleClient {

    /**
     * 查询指定租户与试点当前唯一生效（{@code ACTIVE}）的发布包快照。
     *
     * @param tenantId  租户 ID
     * @param pilotCode 试点编码（通常对应流程定义 {@code flowCode}）
     * @return 当前生效发布包快照（若该试点未启用发布包门禁则 {@code data} 为 {@code null}）
     */
    @GetExchange("/active")
    R<WorkflowActiveBundleSnapshot> getActiveBundle(
            @RequestParam("tenantId") String tenantId,
            @RequestParam("pilotCode") String pilotCode
    );

    /**
     * 登记流程/Run 启动时的 Trace 与生效发布包版本关联。
     *
     * @param request 登记请求
     * @return 统一响应
     */
    @PostExchange("/traces/start")
    R<Void> registerTraceStart(@RequestBody WorkflowTraceStartRequest request);

    /**
     * 受控动作确认生效后事后补记 Trace 的 {@code actionId} 与 {@code externalReceiptId}。
     *
     * @param request 补记请求
     * @return 统一响应
     */
    @PostExchange("/traces/receipt")
    R<Void> patchTraceReceipt(@RequestBody WorkflowTraceReceiptPatchRequest request);
}
