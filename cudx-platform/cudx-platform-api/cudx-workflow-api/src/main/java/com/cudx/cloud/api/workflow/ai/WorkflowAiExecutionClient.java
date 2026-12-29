package com.cudx.cloud.api.workflow.ai;

import com.cudx.cloud.common.api.R;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

/**
 * 工作流引擎调用 AI 运行时统一无状态推理接口的平台侧最小内部客户端契约。
 * <p>
 * 由平台工作流契约模块（{@code cudx-workflow-api}）定义，由 AI 域服务（{@code cudx-agent-runtime}）提供实现，
 * 避免 {@code cudx-platform} 反向依赖 {@code cudx-ai-api}。
 */
@HttpExchange("http://cudx-agent-runtime/api/v1/ai/internal")
public interface WorkflowAiExecutionClient {

    /**
     * 同步执行一次工作流 AI 节点推理调用。
     *
     * @param request 工作流 AI 调用最小请求契约
     * @return 统一响应包装结果
     */
    @PostExchange("/invoke")
    R<WorkflowAiInvokeResponse> invoke(@RequestBody WorkflowAiInvokeRequest request);
}
