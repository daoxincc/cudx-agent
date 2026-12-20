package com.cudx.cloud.api.runtime.client;

import com.cudx.cloud.api.runtime.dto.AiInvokeRequest;
import com.cudx.cloud.api.runtime.dto.AiInvokeResponse;
import com.cudx.cloud.common.api.R;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

/**
 * 智能体核心执行引擎（{@code cudx-agent-runtime}）统一无状态 AI 能力内部客户端。
 * <p>
 * 面向工作流引擎、外围业务服务（{@code cudx-biz}）提供一站式 Prompt / Agent / Skill 同步推理，
 * 自动收敛模型路由、工具挂载、风险评估、Token 计费与全链路审计。
 */
@HttpExchange("http://cudx-agent-runtime/api/v1/ai/internal")
public interface AiExecutionClient {

    /**
     * 同步执行一次无状态 AI 能力调用。
     *
     * @param request 统一调用请求
     * @return 包含文本、结构化数据、引用与 Token 统计的响应
     */
    @PostExchange("/invoke")
    R<AiInvokeResponse> invoke(@RequestBody AiInvokeRequest request);
}
