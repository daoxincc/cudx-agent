package com.cudx.cloud.runtime.service;

import com.cudx.cloud.api.runtime.dto.AiInvokeRequest;
import com.cudx.cloud.api.runtime.dto.AiInvokeResponse;

/**
 * 统一无状态 AI 能力同步执行服务接口。
 * <p>
 * 面向工作流引擎与外围垂直业务服务（{@code cudx-biz}），集中收敛多模型路由、
 * Prompt 工坊渲染、Agent 应用快照、技能执行、业务工具调用、Token 计费与审计上报。
 */
public interface UnifiedAiExecutionService {

    /**
     * 执行一次无状态 AI 推理请求。
     *
     * @param request 统一调用请求
     * @return 执行响应结果
     */
    AiInvokeResponse invoke(AiInvokeRequest request);
}
