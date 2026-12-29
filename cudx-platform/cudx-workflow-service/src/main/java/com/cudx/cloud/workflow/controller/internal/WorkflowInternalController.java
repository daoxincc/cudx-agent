package com.cudx.cloud.workflow.controller.internal;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cudx.cloud.api.workflow.ai.WorkflowAiNodeContractDTO;
import com.cudx.cloud.api.workflow.ai.WorkflowAiNodeRequestBuilder;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import io.swagger.v3.oas.annotations.Hidden;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 工作流内部契约控制器（仅供内网 {@code @HttpExchange} 调用，网关已阻断 {@code /api/v1/workflow/internal/**}）。
 */
@Slf4j
@Hidden
@RestController
@RequestMapping("/workflow/internal")
public class WorkflowInternalController {

    private final WfDefinitionVersionMapper versionMapper;
    private final ObjectMapper objectMapper;

    /**
     * 构造工作流内部契约控制器。
     *
     * @param versionMapper 流程发布版本快照 Mapper
     * @param objectMapper  Jackson 3 对象映射器
     */
    public WorkflowInternalController(WfDefinitionVersionMapper versionMapper, ObjectMapper objectMapper) {
        this.versionMapper = versionMapper;
        this.objectMapper = objectMapper;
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
        String safeTenant = (tenantId != null && !tenantId.isBlank()) ? tenantId.trim() : "default";
        WfDefinitionVersionEntity ver = versionMapper.selectOne(
                new LambdaQueryWrapper<WfDefinitionVersionEntity>()
                        .eq(WfDefinitionVersionEntity::getTenantId, safeTenant)
                        .eq(WfDefinitionVersionEntity::getDefinitionId, definitionId)
                        .eq(WfDefinitionVersionEntity::getVersion, version));
        if (ver == null || ver.getGraphJson() == null || ver.getGraphJson().isBlank()) {
            // 指定工作流发布版本不存在: definitionId={0}, version={1}
            throw BusinessException.of(WorkflowErrorCode.VERSION_NOT_FOUND, definitionId, version);
        }
        WorkflowGraph graph;
        try {
            graph = objectMapper.readValue(ver.getGraphJson(), WorkflowGraph.class);
        } catch (Exception ex) {
            log.warn("Failed to parse workflow graph JSON for definition={} version={}: {}",
                    definitionId, version, ex.getMessage());
            // 工作流版本流程图解析失败
            throw BusinessException.of(WorkflowErrorCode.VERSION_GRAPH_PARSE_FAILED);
        }
        List<WorkflowAiNodeContractDTO> contracts = new ArrayList<>();
        if (graph != null && graph.nodes() != null) {
            for (WorkflowGraph.WorkflowNode node : graph.nodes()) {
                if (node == null || !WorkflowNodeType.AI_AGENT.name().equalsIgnoreCase(node.type())) {
                    continue;
                }
                contracts.add(WorkflowAiNodeRequestBuilder.fromNodeConfig(
                        node.id(), node.label(), node.safeConfig()));
            }
        }
        return R.ok(contracts);
    }
}
