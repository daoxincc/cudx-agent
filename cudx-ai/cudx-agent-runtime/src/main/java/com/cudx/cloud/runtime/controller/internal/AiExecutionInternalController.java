package com.cudx.cloud.runtime.controller.internal;

import com.cudx.cloud.api.runtime.dto.AiInvokeRequest;
import com.cudx.cloud.api.runtime.dto.AiInvokeResponse;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.runtime.service.UnifiedAiExecutionService;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 统一无状态 AI 能力内部调用控制器（仅供内网 {@code @HttpExchange} 调用，网关层已阻断外部访问）。
 */
@Hidden
@RestController
@RequestMapping("/api/v1/ai/internal")
public class AiExecutionInternalController {

    private final UnifiedAiExecutionService executionService;

    /**
     * 构造统一 AI 能力内部控制器。
     *
     * @param executionService 统一无状态 AI 执行服务
     */
    public AiExecutionInternalController(UnifiedAiExecutionService executionService) {
        this.executionService = executionService;
    }

    /**
     * 同步执行一次无状态 AI 能力调用（支持 Prompt 工坊 / Agent 应用 / 技能 / 直接推理）。
     *
     * @param request 统一调用请求
     * @return 执行响应结果
     */
    @PostMapping("/invoke")
    public R<AiInvokeResponse> invoke(@RequestBody AiInvokeRequest request) {
        return R.ok(executionService.invoke(request));
    }
}
