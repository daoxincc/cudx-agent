package com.cudx.cloud.workflow.controller.internal;

import com.cudx.cloud.api.workflow.ai.WorkflowAiNodeContractDTO;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.workflow.service.WorkflowDefinitionService;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * 工作流内部契约控制器（仅供内网 {@code @HttpExchange} 调用，网关已阻断 {@code /api/v1/workflow/internal/**}）。
 */
@Hidden
@RestController
@RequestMapping("/workflow/internal")
public class WorkflowInternalController {

    private final WorkflowDefinitionService definitionService;

    /**
     * 构造工作流内部契约控制器。
     *
     * @param definitionService 流程定义与版本服务
     */
    public WorkflowInternalController(WorkflowDefinitionService definitionService) {
        this.definitionService = definitionService;
    }

    /**
     * 查询指定工作流发布版本中全部 AI 节点的生产执行与输出契约。
     *
     * @param definitionId 流程定义 ID
     * @param version      已发布的流程版本号
     * @param tenantId     租户 ID
     * @return 该版本内 AI 节点契约列表
     */
    @GetMapping("/definitions/{definitionId}/versions/{version}/ai-node-contracts")
    public R<List<WorkflowAiNodeContractDTO>> listAiNodeContracts(
            @PathVariable("definitionId") UUID definitionId,
            @PathVariable("version") Integer version,
            @RequestParam("tenantId") String tenantId
    ) {
        return R.ok(definitionService.listAiNodeContracts(definitionId, version, tenantId));
    }
}
