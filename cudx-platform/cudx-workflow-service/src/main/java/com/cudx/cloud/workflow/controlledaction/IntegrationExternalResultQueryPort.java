package com.cudx.cloud.workflow.controlledaction;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cudx.cloud.api.integration.client.IntegrationClient;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeResponse;
import com.cudx.cloud.api.integration.enums.IntegrationCallerModule;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.mapper.WfDefinitionVersionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 基于集成中心（{@link IntegrationClient}）的受控动作外部结果查证生产实现（Wave 1 G2）。
 * <p>
 * 按稳定 {@code actionId} 向外部系统查询真实落账结果：
 * <ul>
 *   <li>严格从服务端绑定的受控契约解析查询端点（优先读取已发布流程定义审批节点配置的
 *       {@code controlledResultQueryEndpointCode}，未显式配置时固定派生为 {@code <endpointCode>.query}），
 *       <b>严禁从动作参数读取轮询端点</b>，防止调用方篡改查询目标；</li>
 *   <li>HTTP 404、5xx、网络超时、空响应或无法识别的状态码一律保守返回 {@link Outcome#UNKNOWN}，绝不将普通 404 误判为拒绝；</li>
 *   <li>仅当外部系统返回 HTTP 2xx 且状态字段明确为终态生效/终态拒绝时才返回对应确定性结论。</li>
 * </ul>
 */
@Slf4j
@Component
public class IntegrationExternalResultQueryPort implements ExternalResultQueryPort {

    private final IntegrationClient integrationClient;
    private final ObjectMapper objectMapper;
    private final WfInstanceMapper instanceMapper;
    private final WfDefinitionVersionMapper versionMapper;

    /**
     * 兼容双参构造（单元测试用）。
     */
    public IntegrationExternalResultQueryPort(IntegrationClient integrationClient, ObjectMapper objectMapper) {
        this(integrationClient, objectMapper, null, null);
    }

    /**
     * 构造外部结果查证客户端实现。
     *
     * @param integrationClient 外部集成中心声明式客户端
     * @param objectMapper      JSON 解析器
     * @param instanceMapper    流程实例 Mapper（用于读取服务端绑定的查询端点契约）
     * @param versionMapper     流程版本快照 Mapper
     */
    @Autowired
    public IntegrationExternalResultQueryPort(
            @Autowired(required = false) IntegrationClient integrationClient,
            ObjectMapper objectMapper,
            @Autowired(required = false) WfInstanceMapper instanceMapper,
            @Autowired(required = false) WfDefinitionVersionMapper versionMapper
    ) {
        this.integrationClient = integrationClient;
        this.objectMapper = objectMapper;
        this.instanceMapper = instanceMapper;
        this.versionMapper = versionMapper;
    }

    @Override
    public QueryResult queryResult(WfControlledActionEntity action) {
        if (action == null || action.getId() == null) {
            return QueryResult.unknown("受控动作记录为空，无法核对外部结果");
        }
        if (integrationClient == null) {
            return QueryResult.unknown("集成客户端未装配，请移交人工对账");
        }
        String queryEndpointCode = resolveServerBoundQueryEndpointCode(action);
        if (queryEndpointCode.isBlank()) {
            return QueryResult.unknown("受控动作未绑定服务端结果查询端点，请移交人工对账");
        }

        Map<String, Object> queryParams = new LinkedHashMap<>();
        queryParams.put("actionId", action.getId().toString());
        if (action.getActionCode() != null && !action.getActionCode().isBlank()) {
            queryParams.put("actionCode", action.getActionCode());
        }
        if (action.getBizObjectId() != null && !action.getBizObjectId().isBlank()) {
            queryParams.put("bizObjectId", action.getBizObjectId());
        }

        IntegrationInvokeRequest req = new IntegrationInvokeRequest(
                action.getTenantId(),
                queryEndpointCode,
                IntegrationCallerModule.WORKFLOW.name(),
                action.getId().toString(),
                queryParams,
                Map.of()
        );

        try {
            R<IntegrationInvokeResponse> resp = integrationClient.invoke(req);
            if (resp == null || resp.code() != 0 || resp.data() == null) {
                return QueryResult.unknown("外部结果查询通道调用失败："
                        + (resp != null && resp.message() != null ? resp.message() : "无响应"));
            }
            return interpretResponse(resp.data());
        } catch (Exception ex) {
            log.warn("受控动作外部结果查询失败，actionId={} endpoint={}，原因：{}",
                    action.getId(), queryEndpointCode, ex.getMessage());
            return QueryResult.unknown("外部结果查询异常（按未知保守处理）：" + ex.getMessage());
        }
    }

    /**
     * 解析外部结果查询响应并映射为受控动作查证结论（非 2xx 或状态不明一律保守返回 UNKNOWN）。
     *
     * @param data 外部集成调用响应体
     * @return 外部结果查证结论
     */
    private QueryResult interpretResponse(IntegrationInvokeResponse data) {
        int statusCode = data.statusCode();
        // 普通 404 / 超时 / 5xx 严禁判为 CONFIRMED_REJECTED，一律返回 UNKNOWN
        if (!data.success() || statusCode < 200 || statusCode >= 300) {
            return QueryResult.unknown("外部结果查询返回非成功状态 HTTP " + statusCode
                    + (data.errorMessage() != null && !data.errorMessage().isBlank() ? "：" + data.errorMessage() : ""));
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        if (data.rawBody() != null && !data.rawBody().isBlank()) {
            payload.putAll(parseJsonMap(data.rawBody()));
        }
        if (data.extractedData() != null && !data.extractedData().isEmpty()) {
            payload.putAll(data.extractedData());
        }

        String rawStatus = firstNonBlank(payload, List.of("status", "actionStatus", "resultStatus", "state"))
                .toUpperCase(Locale.ROOT);
        String receiptId = firstNonBlank(payload,
                List.of("externalReceiptId", "receiptId", "orderChangeId", "txId", "id"));
        String message = firstNonBlank(payload, List.of("message", "msg", "reason", "detail"));

        if ("CONFIRMED".equals(rawStatus) || "CONFIRMED_EFFECTIVE".equals(rawStatus)
                || "EFFECTIVE".equals(rawStatus) || "SUCCEEDED".equals(rawStatus) || "SUCCESS".equals(rawStatus)) {
            if (receiptId.isBlank()) {
                return QueryResult.unknown("外部查询声明已生效但缺少回执号，保守转未知");
            }
            return QueryResult.confirmedEffective(receiptId,
                    message.isBlank() ? "外部系统查询确认已生效" : message);
        }
        if ("CONFIRMED_REJECTED".equals(rawStatus) || "FINAL_REJECTED".equals(rawStatus)
                || "REJECTED".equals(rawStatus) || "FAILED_FINAL".equals(rawStatus)) {
            return QueryResult.confirmedRejected(
                    message.isBlank() ? "外部系统明确确认动作未生效且已最终拒绝" : message);
        }
        if ("ACCEPTED".equals(rawStatus) || "PENDING".equals(rawStatus) || "PROCESSING".equals(rawStatus)) {
            return QueryResult.acceptedPending(
                    message.isBlank() ? "外部系统正在异步处理中" : message);
        }
        return QueryResult.unknown("外部结果查询返回未识别状态[" + rawStatus + "]，按未知保守处理");
    }

    /**
     * 仅从服务端受控契约解析结果查询端点（严禁读取客户端可控的 {@code normalizedParams}）：
     * 优先读取已发布流程定义审批节点配置的 {@code controlledResultQueryEndpointCode}，
     * 未显式配置时固定派生为 {@code <endpointCode>.query}。
     */
    String resolveServerBoundQueryEndpointCode(WfControlledActionEntity action) {
        if (instanceMapper != null && versionMapper != null && action.getInstanceId() != null) {
            try {
                WfInstanceEntity instance = instanceMapper.selectById(action.getInstanceId());
                if (instance != null && instance.getDefinitionId() != null && instance.getVersion() != null) {
                    WfDefinitionVersionEntity version = versionMapper.selectOne(
                            new LambdaQueryWrapper<WfDefinitionVersionEntity>()
                                    .eq(WfDefinitionVersionEntity::getDefinitionId, instance.getDefinitionId())
                                    .eq(WfDefinitionVersionEntity::getVersion, instance.getVersion()));
                    if (version != null && version.getGraphJson() != null && !version.getGraphJson().isBlank()) {
                        WorkflowGraph graph = objectMapper.readValue(version.getGraphJson(), WorkflowGraph.class);
                        if (graph != null && graph.nodes() != null) {
                            for (WorkflowGraph.WorkflowNode node : graph.nodes()) {
                                Map<String, Object> cfg = node.safeConfig();
                                String cfgAction = cfg.get("controlledActionCode") != null
                                        ? String.valueOf(cfg.get("controlledActionCode")).trim()
                                        : "";
                                String cfgEndpoint = cfg.get("controlledEndpointCode") != null
                                        ? String.valueOf(cfg.get("controlledEndpointCode")).trim()
                                        : "";
                                if (action.getActionCode() != null && action.getActionCode().trim().equals(cfgAction)
                                        && action.getEndpointCode() != null && action.getEndpointCode().trim().equals(cfgEndpoint)) {
                                    Object boundQuery = cfg.get("controlledResultQueryEndpointCode");
                                    if (boundQuery != null && !String.valueOf(boundQuery).isBlank()) {
                                        return String.valueOf(boundQuery).trim();
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (Exception ex) {
                log.warn("从流程定义解析服务端绑定查询端点失败，actionId={}，原因：{}",
                        action.getId(), ex.getMessage());
            }
        }
        if (action.getEndpointCode() != null && !action.getEndpointCode().isBlank()) {
            return action.getEndpointCode().trim() + ".query";
        }
        return "";
    }

    /**
     * 按候选键名顺序提取映射中的首个非空字符串值。
     *
     * @param map  源字段映射
     * @param keys 候选键名列表
     * @return 首个非空并去首尾空格的值（均为空时返回空字符串）
     */
    private String firstNonBlank(Map<String, Object> map, List<String> keys) {
        for (String key : keys) {
            Object val = map.get(key);
            if (val != null && !String.valueOf(val).isBlank()) {
                return String.valueOf(val).trim();
            }
        }
        return "";
    }

    /**
     * 将 JSON 字符串安全解析为键值映射，解析失败时返回空映射。
     *
     * @param json JSON 字符串
     * @return 解析后的键值映射
     */
    private Map<String, Object> parseJsonMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {});
            return parsed != null ? parsed : Map.of();
        } catch (Exception ex) {
            return Map.of();
        }
    }
}
