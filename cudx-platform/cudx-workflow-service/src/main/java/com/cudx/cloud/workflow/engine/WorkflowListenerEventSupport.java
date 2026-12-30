package com.cudx.cloud.workflow.engine;

import com.cudx.cloud.api.workflow.enums.WorkflowListenerEventType;
import com.cudx.cloud.api.workflow.enums.WorkflowListenerExecMode;
import com.cudx.cloud.api.workflow.enums.WorkflowListenerFailurePolicy;
import com.cudx.cloud.api.workflow.enums.WorkflowListenerTargetType;
import com.cudx.cloud.api.workflow.listener.WorkflowListenerEvent;
import com.cudx.cloud.api.workflow.listener.WorkflowListenerResult;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.util.JsonSupport;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * 工作流业务监听器事件与指纹协作者。
 * <p>
 * 负责节点监听器配置提取、确定性幂等事件 ID 与输入摘要计算、事件对象组装、
 * 响应变量解析以及截断 JSON 前缀标量提取等纯无状态逻辑。
 */
@Slf4j
final class WorkflowListenerEventSupport {

    private final ObjectMapper objectMapper;

    /**
     * 构造事件与指纹协作者。
     *
     * @param objectMapper Jackson 对象映射器
     */
    WorkflowListenerEventSupport(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * 节点上解析出的单条业务监听器配置规格。
     *
     * @param enabled       是否启用
     * @param eventType     监听事件类型
     * @param targetType    调用目标类型（内部微服务或外部集成接口）
     * @param targetService 目标微服务名
     * @param handlerCode   内部服务处理器编码
     * @param endpointCode  外部集成接口编码
     * @param execMode      执行模式（SYNC / ASYNC）
     * @param failurePolicy 失败策略（BLOCK / IGNORE）
     * @param extraParams   静态扩展参数
     */
    record ListenerSpec(
            boolean enabled,
            WorkflowListenerEventType eventType,
            WorkflowListenerTargetType targetType,
            String targetService,
            String handlerCode,
            String endpointCode,
            WorkflowListenerExecMode execMode,
            WorkflowListenerFailurePolicy failurePolicy,
            Map<String, Object> extraParams
    ) {}

    /**
     * 确定性监听器事件 ID 的计算作用域（租户 + 实例 + 节点 + 执行作用域键 + 可选输入指纹）。
     *
     * @param tenantId     租户 ID
     * @param instanceId   流程实例 ID
     * @param nodeId       节点 ID
     * @param executionKey 节点执行 ID 或任务 ID
     * @param inputDigest  规范化输入指纹（为空时按历史 10 段格式计算，用于向后兼容存量日志）
     */
    record DeterministicEventScope(
            String tenantId,
            UUID instanceId,
            String nodeId,
            String executionKey,
            String inputDigest
    ) {}

    /**
     * 事件构造所需的表单与流程上下文变量快照。
     *
     * @param formData  表单数据 Map
     * @param variables 流程变量 Map
     */
    record EventDataSnapshot(Map<String, Object> formData, Map<String, Object> variables) {}

    /**
     * 从节点配置中提取已启用且匹配目标事件类型的业务监听器规格列表。
     *
     * @param node        流程图节点
     * @param targetEvent 目标事件类型
     * @return 匹配的监听器规格列表
     */
    @SuppressWarnings("unchecked")
    List<ListenerSpec> extractListeners(WorkflowGraph.WorkflowNode node, WorkflowListenerEventType targetEvent) {
        Object raw = node.safeConfig().get("listeners");
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            return List.of();
        }
        List<ListenerSpec> matched = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                continue;
            }
            Object enabledObj = map.get("enabled");
            boolean enabled = enabledObj == null
                    || Boolean.TRUE.equals(enabledObj)
                    || "true".equalsIgnoreCase(String.valueOf(enabledObj));
            if (!enabled) {
                continue;
            }
            WorkflowListenerEventType evType = WorkflowListenerEventType.parseOrNull(asString(map.get("eventType")));
            if (evType != targetEvent) {
                continue;
            }
            Map<String, Object> extraParams = parseExtraParams(map.get("extraParams"));
            matched.add(new ListenerSpec(
                    true,
                    evType,
                    WorkflowListenerTargetType.parseOrDefault(asString(map.get("targetType"))),
                    asString(map.get("targetService")),
                    asString(map.get("handlerCode")),
                    asString(map.get("endpointCode")),
                    WorkflowListenerExecMode.parseOrDefault(asString(map.get("execMode"))),
                    WorkflowListenerFailurePolicy.parseOrDefault(asString(map.get("failurePolicy"))),
                    extraParams
            ));
        }
        return matched;
    }

    /**
     * 基于确定性执行作用域与输入指纹计算稳定幂等 {@code eventId}；无作用域时退化为随机 UUIDv7。
     * <p>
     * 纳入规范化表单与审批意见指纹后，原样重试将命中同一 {@code eventId} 防重放，
     * 而修改表单或意见后重提同一待办将生成全新 {@code eventId}，避免复用旧输入的校验结果或被外部系统幂等表误吞。
     *
     * @param ctx         监听器触发上下文
     * @param spec        监听器规格配置
     * @param specIndex   监听器在节点配置中的声明序号
     * @param inputDigest 本次触发的规范化输入指纹（表单 + 审批意见）
     * @return 唯一事件 ID 字符串
     */
    String resolveEventId(
            WorkflowListenerDispatcher.ListenerTriggerContext ctx,
            ListenerSpec spec,
            int specIndex,
            String inputDigest
    ) {
        if (ctx.executionKey() == null || ctx.executionKey().isBlank()) {
            return UuidV7Util.nextId().toString();
        }
        WfInstanceEntity inst = ctx.instance();
        String tenantId = inst.getTenantId() != null && !inst.getTenantId().isBlank()
                ? inst.getTenantId()
                : TenantConstants.DEFAULT_TENANT;
        return computeDeterministicEventId(
                new DeterministicEventScope(tenantId, inst.getId(), ctx.node().id(), ctx.executionKey().trim(), inputDigest),
                ctx.eventType(),
                spec,
                specIndex
        );
    }

    /**
     * 基于作用域、事件类型、监听器目标及声明序号计算稳定的确定性 UUIDv3 事件标识。
     *
     * @param scope     确定性作用域
     * @param eventType 监听事件类型
     * @param spec      监听器规格
     * @param specIndex 监听器在节点配置中的序号
     * @return 确定性事件 ID 字符串
     */
    String computeDeterministicEventId(
            DeterministicEventScope scope,
            WorkflowListenerEventType eventType,
            ListenerSpec spec,
            int specIndex
    ) {
        String baseSeed = String.join("|",
                scope.tenantId(),
                scope.instanceId() != null ? scope.instanceId().toString() : "",
                scope.nodeId() != null ? scope.nodeId() : "",
                scope.executionKey(),
                eventType.name(),
                spec.targetType().name(),
                spec.targetService() != null ? spec.targetService() : "",
                spec.handlerCode() != null ? spec.handlerCode() : "",
                spec.endpointCode() != null ? spec.endpointCode() : "",
                String.valueOf(specIndex));
        String seed = (scope.inputDigest() != null && !scope.inputDigest().isBlank())
                ? baseSeed + "|" + scope.inputDigest()
                : baseSeed;
        return UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8)).toString();
    }

    /**
     * 对本次监听器触发的表单数据、去噪后的流程变量与审批意见计算 SHA-256 指纹。
     * <p>
     * 流程变量在摘要前会剥离 {@code writebackAt} 等非业务语义时间戳，防止受控动作回写重试误判输入变化，
     * 同时保证并行分支更新额度/余额等业务变量时能即时生成全新 {@code eventId} 重新校验。
     *
     * @param formData  流程表单数据
     * @param variables 当前流程变量快照
     * @param comment   审批意见（可为空）
     * @return 64 位小写十六进制 SHA-256 摘要
     */
    String computeInputDigest(
            Map<String, Object> formData,
            Map<String, Object> variables,
            String comment
    ) {
        Object canonicalForm = canonicalizeForDigest(formData != null ? formData : Map.of(), false);
        Object canonicalVars = canonicalizeForDigest(variables != null ? variables : Map.of(), true);
        String canonicalFormJson = writeJsonSafe(canonicalForm);
        String canonicalVarsJson = writeJsonSafe(canonicalVars);
        String safeComment = comment != null ? comment : "";
        String payload = canonicalFormJson + "\n" + canonicalVarsJson + "\n" + safeComment;
        return sha256Hex(payload);
    }

    /**
     * 计算过渡期旧两段输入指纹（仅表单 + 审批意见，用于兼容旧日志反查）。
     *
     * @param formData 流程表单数据
     * @param comment  审批意见
     * @return 64 位小写十六进制 SHA-256 摘要
     */
    String computeLegacyFormCommentDigest(Map<String, Object> formData, String comment) {
        Object canonicalForm = canonicalizeForDigest(formData != null ? formData : Map.of(), false);
        String canonicalJson = writeJsonSafe(canonicalForm);
        String safeComment = comment != null ? comment : "";
        return sha256Hex(canonicalJson + "\n" + safeComment);
    }

    /**
     * 计算 UTF-8 文本的 SHA-256 十六进制摘要。
     *
     * @param payload 待摘要文本
     * @return 64 位小写十六进制 SHA-256 摘要
     */
    private String sha256Hex(String payload) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(payload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }

    /**
     * 递归规范化待摘要对象：Map 按键字典序排序，List 保持元素顺序并递归规范化，消除 JSON 键序差异；
     * 可选剥离 {@code writebackAt} 等易变时间戳字段。
     *
     * @param value         待规范化对象
     * @param stripVolatile 是否剥离非业务语义时间戳字段
     * @return 规范化后的对象
     */
    private Object canonicalizeForDigest(Object value, boolean stripVolatile) {
        if (value instanceof Map<?, ?> map) {
            TreeMap<String, Object> sorted = new TreeMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() == null) {
                    continue;
                }
                String key = String.valueOf(entry.getKey());
                if (stripVolatile && "writebackAt".equals(key)) {
                    continue;
                }
                sorted.put(key, canonicalizeForDigest(entry.getValue(), stripVolatile));
            }
            return sorted;
        }
        if (value instanceof List<?> list) {
            List<Object> normalized = new ArrayList<>(list.size());
            for (Object item : list) {
                normalized.add(canonicalizeForDigest(item, stripVolatile));
            }
            return normalized;
        }
        return value;
    }

    /**
     * 组装待派发的工作流业务监听器事件载荷。
     *
     * @param eventId  事件唯一 ID
     * @param ctx      触发上下文
     * @param spec     监听器规格配置
     * @param snapshot 表单与变量数据快照
     * @return 标准监听器事件对象
     */
    WorkflowListenerEvent buildEvent(
            String eventId,
            WorkflowListenerDispatcher.ListenerTriggerContext ctx,
            ListenerSpec spec,
            EventDataSnapshot snapshot
    ) {
        WfInstanceEntity inst = ctx.instance();
        return new WorkflowListenerEvent(
                eventId,
                ctx.eventType().name(),
                inst.getTenantId() != null ? inst.getTenantId() : TenantConstants.DEFAULT_TENANT,
                inst.getOrgId() != null ? inst.getOrgId().toString() : "",
                inst.getId().toString(),
                inst.getBizKey() != null ? inst.getBizKey() : "",
                inst.getFlowCode() != null ? inst.getFlowCode() : "",
                inst.getFlowName() != null ? inst.getFlowName() : "",
                ctx.node().id(),
                ctx.node().label() != null ? ctx.node().label() : ctx.node().id(),
                ctx.node().type() != null ? ctx.node().type() : "",
                ctx.taskId() != null ? ctx.taskId().toString() : "",
                ctx.operatorId() != null ? ctx.operatorId() : "",
                ctx.operatorName() != null ? ctx.operatorName() : "",
                ctx.comment() != null ? ctx.comment() : "",
                snapshot.formData(),
                snapshot.variables(),
                spec.extraParams()
        );
    }

    /**
     * 安全反序列化监听请求载荷为 {@link WorkflowListenerEvent}，解析失败或为空时返回 null。
     *
     * @param requestPayload 请求载荷 JSON 文本
     * @return 解析得到的事件对象或 null
     */
    WorkflowListenerEvent parseListenerEventOrNull(String requestPayload) {
        if (requestPayload == null || requestPayload.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(requestPayload, WorkflowListenerEvent.class);
        } catch (Exception ex) {
            return null;
        }
    }

    /**
     * 校验监听器响应载荷 JSON 是否可被正常反序列化为 {@link WorkflowListenerResult}。
     *
     * @param responsePayload 响应载荷 JSON
     * @return 空或可正常解析返回 true，否则返回 false
     */
    boolean isResponsePayloadParsable(String responsePayload) {
        if (responsePayload == null || responsePayload.isBlank()) {
            return true;
        }
        try {
            objectMapper.readValue(responsePayload, WorkflowListenerResult.class);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    /**
     * 从已成功监听器日志的响应载荷中恢复同步回写变量；若非空载荷损坏无法解析，按 fail-closed 阻断推进，防止静默丢变量。
     *
     * @param eventId         事件 ID
     * @param responsePayload 监听器响应载荷 JSON
     * @return 恢复出的同步回写变量映射，无回写变量时返回空 Map
     */
    Map<String, Object> extractResultVariables(String eventId, String responsePayload) {
        if (responsePayload == null || responsePayload.isBlank()) {
            return Map.of();
        }
        try {
            WorkflowListenerResult cached = objectMapper.readValue(responsePayload, WorkflowListenerResult.class);
            if (cached != null && cached.success() && cached.variables() != null && !cached.variables().isEmpty()) {
                return cached.variables();
            }
            return Map.of();
        } catch (Exception ex) {
            log.error("已成功监听器日志的响应载荷已损坏，无法恢复回写变量: eventId={}, error={}", eventId, ex.getMessage());
            // 已成功监听器日志（{0}）的响应载荷已损坏，无法安全恢复回写变量
            throw BusinessException.of(WorkflowErrorCode.LISTENER_RESULT_PAYLOAD_CORRUPTED, eventId);
        }
    }

    /**
     * 使用流式 {@link JsonParser} 从截断的旧版 JSON 前缀中安全提取位于 {@code formData}/{@code variables} 之前的顶级字符串标量字段，
     * 遇到截断边界即停止，避免正则回溯风险并正确还原 JSON 转义字符。
     *
     * @param rawJson 原始或截断的请求载荷 JSON 文本
     * @return 提取出的顶级字符串标量字段映射
     */
    Map<String, String> extractScalarPrefixFields(String rawJson) {
        Map<String, String> extracted = new LinkedHashMap<>();
        if (rawJson == null || rawJson.isBlank()) {
            return extracted;
        }
        try (JsonParser parser = objectMapper.createParser(rawJson)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                return extracted;
            }
            while (true) {
                JsonToken token = parser.nextToken();
                if (token == null || token == JsonToken.END_OBJECT) {
                    break;
                }
                if (token != JsonToken.PROPERTY_NAME) {
                    break;
                }
                String fieldName = parser.currentName();
                JsonToken valueToken = parser.nextToken();
                if (valueToken == null) {
                    break;
                }
                if (valueToken == JsonToken.VALUE_STRING) {
                    if ("nodeType".equals(fieldName)
                            || "taskId".equals(fieldName)
                            || "operatorId".equals(fieldName)
                            || "operatorName".equals(fieldName)
                            || "comment".equals(fieldName)) {
                        extracted.put(fieldName, parser.getString());
                    }
                } else if (valueToken == JsonToken.START_OBJECT || valueToken == JsonToken.START_ARRAY) {
                    parser.skipChildren();
                }
            }
        } catch (Exception ex) {
            log.debug("流式提取截断 JSON 前缀标量字段到达截断边界，停止继续解析: {}", ex.getMessage());
        }
        return extracted;
    }

    /**
     * 解析监听器配置的静态扩展参数（兼容 Map 与 JSON 字符串）。
     *
     * @param raw 原始扩展参数配置
     * @return 扩展参数 Map
     */
    @SuppressWarnings("unchecked")
    Map<String, Object> parseExtraParams(Object raw) {
        if (raw instanceof Map<?, ?> map) {
            return new LinkedHashMap<>((Map<String, Object>) map);
        }
        if (raw instanceof String json && !json.isBlank()) {
            return readJsonMap(json);
        }
        return Map.of();
    }

    /**
     * 安全反序列化 JSON 对象字符串为有序 Map，失败时记告警并返回空 Map。
     *
     * @param json JSON 字符串
     * @return 解析后的 Map
     */
    Map<String, Object> readJsonMap(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (Exception ex) {
            log.warn("解析工作流监听器 JSON 对象映射失败: {}", ex.getMessage());
            return new LinkedHashMap<>();
        }
    }

    /**
     * 使用公共 JSON 工具安全序列化对象为 JSON 字符串。
     *
     * @param value 待序列化对象
     * @return JSON 文本
     */
    String writeJsonSafe(Object value) {
        return JsonSupport.toJson(objectMapper, value);
    }

    /**
     * 将对象安全转换为去首尾空白的字符串，null 时返回空串。
     *
     * @param val 原始对象
     * @return 去空白字符串
     */
    String asString(Object val) {
        return val != null ? String.valueOf(val).trim() : "";
    }

    /**
     * 安全解析字符串为 UUID，为空或格式非法时返回 null。
     *
     * @param raw UUID 字符串
     * @return UUID 或 null
     */
    UUID parseUuidOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /**
     * 将字符串按最大长度安全截断，超出部分追加截断标记。
     *
     * @param s      原始字符串
     * @param maxLen 允许的最大长度
     * @return 截断后的字符串
     */
    String truncate(String s, int maxLen) {
        if (s == null) {
            return "";
        }
        return s.length() <= maxLen ? s : s.substring(0, maxLen) + "...(truncated)";
    }
}
