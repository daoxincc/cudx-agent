package com.cudx.cloud.api.workflow.client;

import com.cudx.cloud.api.workflow.ai.WorkflowAiNodeContractDTO;
import com.cudx.cloud.common.api.R;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

import java.util.List;
import java.util.UUID;

/**
 * 工作流服务内部契约客户端（仅供内网微服务调用，网关已阻断 {@code /api/v1/workflow/internal/**}）。
 */
@HttpExchange("http://cudx-workflow-service/api/v1/workflow/internal")
public interface WorkflowInternalClient {

    /**
     * 查询指定工作流发布版本中全部 AI 节点的生产执行与输出契约。
     *
     * @param definitionId 流程定义 ID
     * @param version      已发布的流程版本号
     * @param tenantId     租户 ID
     * @return 该版本中 AI 节点契约列表
     */
    @GetExchange("/definitions/{definitionId}/versions/{version}/ai-node-contracts")
    R<List<WorkflowAiNodeContractDTO>> listAiNodeContracts(
            @PathVariable("definitionId") UUID definitionId,
            @PathVariable("version") Integer version,
            @RequestParam("tenantId") String tenantId
    );
}
