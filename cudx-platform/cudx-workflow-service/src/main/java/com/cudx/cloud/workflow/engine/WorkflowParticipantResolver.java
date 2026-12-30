package com.cudx.cloud.workflow.engine;

import com.cudx.cloud.api.system.enums.StarterRuleType;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.enums.OrgParticipantMode;
import com.cudx.cloud.workflow.enums.WorkflowParticipantType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 工作流动态参与者解析器：将混合配置的「人员 + 角色 + 组织全部成员 + 组织负责人 + 发起人维度 + 表单人员字段」
 * 实时展开为去重后的活跃用户列表。
 * <p>
 * 兼容新格式混合列表（{@code assignees} / {@code ccTargets}）与旧版纯 ID 列表（{@code assigneeIds} / {@code ccUserIds}）。
 */
@Slf4j
@Component
public class WorkflowParticipantResolver {

    private final RestClient systemClient;
    private final ObjectMapper objectMapper;

    public WorkflowParticipantResolver(@LoadBalanced RestClient.Builder builder, ObjectMapper objectMapper) {
        this.systemClient = builder.clone().baseUrl("http://cudx-system-service").build();
        this.objectMapper = objectMapper;
    }

    /**
     * 解析后的实际执行人（活跃用户）。
     *
     * @param userId      用户 ID
     * @param displayName 展示名称
     */
    public record ResolvedParticipant(String userId, String displayName) {}

    /**
     * 节点配置中参与者字段键名映射（兼容新版混合列表与旧版纯用户 ID 列表）。
     *
     * @param targetsKey     新版混合配置键名（如 {@code assignees} / {@code ccTargets}）
     * @param legacyIdsKey   旧版用户 ID 列表键名（如 {@code assigneeIds} / {@code ccUserIds}）
     * @param legacyNamesKey 旧版用户名称列表键名（如 {@code assigneeNames} / {@code ccUserNames}）
     */
    public record TargetKeys(String targetsKey, String legacyIdsKey, String legacyNamesKey) {
        public static final TargetKeys APPROVAL = new TargetKeys("assignees", "assigneeIds", "assigneeNames");
        public static final TargetKeys CC = new TargetKeys("ccTargets", "ccUserIds", "ccUserNames");
    }

    /**
     * 按节点配置与流程实例上下文解析最终参与者列表。
     *
     * @param instance 流程实例（提供租户、发起人、发起组织、表单数据）
     * @param config   节点配置 Map
     * @param keys     配置字段键名映射
     * @return 去重后的活跃用户列表
     */
    public List<ResolvedParticipant> resolve(
            WfInstanceEntity instance,
            Map<String, Object> config,
            TargetKeys keys
    ) {
        if (instance == null || config == null || keys == null) {
            return List.of();
        }
        String tenantId = instance.getTenantId();
        List<String> userIds = new ArrayList<>();
        List<String> roleCodes = new ArrayList<>();
        List<String> orgMemberIds = new ArrayList<>();
        List<String> orgLeaderIds = new ArrayList<>();
        List<Map<String, Object>> starterRules = new ArrayList<>();
        Map<String, String> fallbackUserNames = new LinkedHashMap<>();
        JsonNode formDataNode = null;
        boolean formDataParsed = false;

        Object rawTargets = config.get(keys.targetsKey());
        if (rawTargets instanceof List<?> list && !list.isEmpty()) {
            for (Object elem : list) {
                if (!(elem instanceof Map<?, ?> item)) {
                    continue;
                }
                WorkflowParticipantType participantType = WorkflowParticipantType.parseOrNull(asString(item.get("type")));
                String id = asString(item.get("id"));
                String name = asString(item.get("name"));
                if (id.isBlank() || participantType == null) {
                    continue;
                }
                if (participantType == WorkflowParticipantType.USER) {
                    userIds.add(id);
                    fallbackUserNames.putIfAbsent(id, name.isBlank() ? id : name);
                } else if (participantType == WorkflowParticipantType.ROLE) {
                    roleCodes.add(id);
                } else if (participantType == WorkflowParticipantType.ORG) {
                    OrgParticipantMode orgMode = extractOrgMode(item.get("extra"));
                    if (orgMode == OrgParticipantMode.LEADER) {
                        orgLeaderIds.add(id);
                    } else {
                        orgMemberIds.add(id);
                    }
                } else if (participantType == WorkflowParticipantType.STARTER) {
                    String ruleType = id.toUpperCase(Locale.ROOT);
                    Map<String, Object> rule = new LinkedHashMap<>();
                    rule.put("ruleType", ruleType);
                    rule.put("level", extractLevel(item.get("extra")));
                    rule.put("escalateIfStarter", extractEscalateIfStarter(item.get("extra")));
                    starterRules.add(rule);
                    if (StarterRuleType.SELF.name().equals(ruleType)
                            && instance.getStarterId() != null && !instance.getStarterId().isBlank()) {
                        String starterName = (instance.getStarterName() != null && !instance.getStarterName().isBlank())
                                ? instance.getStarterName()
                                : instance.getStarterId();
                        fallbackUserNames.putIfAbsent(instance.getStarterId(), starterName);
                    }
                } else if (participantType == WorkflowParticipantType.FORM_USER) {
                    if (!formDataParsed) {
                        formDataNode = parseFormDataNode(instance.getFormData());
                        formDataParsed = true;
                    }
                    List<String> fieldUserIds = extractFormUserIds(formDataNode, id);
                    for (String uid : fieldUserIds) {
                        userIds.add(uid);
                        fallbackUserNames.putIfAbsent(uid, uid);
                    }
                }
            }
        } else {
            // 向下兼容旧格式 assigneeIds / ccUserIds
            List<String> legacyIds = extractStringList(config.get(keys.legacyIdsKey()));
            List<String> legacyNames = extractStringList(config.get(keys.legacyNamesKey()));
            for (int i = 0; i < legacyIds.size(); i++) {
                String uid = legacyIds.get(i);
                String uname = i < legacyNames.size() && !legacyNames.get(i).isBlank() ? legacyNames.get(i) : uid;
                userIds.add(uid);
                fallbackUserNames.putIfAbsent(uid, uname);
            }
        }

        if (userIds.isEmpty() && roleCodes.isEmpty() && orgMemberIds.isEmpty()
                && orgLeaderIds.isEmpty() && starterRules.isEmpty()) {
            return List.of();
        }

        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("tenantId", tenantId != null && !tenantId.isBlank() ? tenantId : TenantConstants.DEFAULT_TENANT);
            payload.put("userIds", userIds);
            payload.put("roleCodes", roleCodes);
            payload.put("orgMemberIds", orgMemberIds);
            payload.put("orgLeaderIds", orgLeaderIds);
            payload.put("starterId", instance.getStarterId());
            payload.put("starterOrgId", instance.getOrgId());
            payload.put("starterRules", starterRules);

            String raw = systemClient.post()
                    .uri("/api/v1/system/internal/participants/resolve")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .body(String.class);

            JsonNode data = objectMapper.readTree(raw).path("data");
            if (data.isArray()) {
                List<ResolvedParticipant> resolved = new ArrayList<>();
                for (JsonNode item : data) {
                    String uid = item.path("id").asText("");
                    if (uid.isBlank()) {
                        continue;
                    }
                    String dname = item.path("displayName").asText(item.path("username").asText(uid));
                    resolved.add(new ResolvedParticipant(uid, dname));
                }
                return resolved;
            }
        } catch (Exception ex) {
            log.warn("调用系统服务解析工作流参与者失败，已降级为直接指定用户列表: {}",
                    ex.getMessage());
        }

        List<ResolvedParticipant> fallback = new ArrayList<>();
        for (Map.Entry<String, String> entry : fallbackUserNames.entrySet()) {
            fallback.add(new ResolvedParticipant(entry.getKey(), entry.getValue()));
        }
        return fallback;
    }

    /**
     * 批量按用户 ID 解析展示名称（用于任务展示兜底与转办/加签姓名补全）。
     *
     * @param tenantId 租户 ID
     * @param userIds  用户 ID 集合
     * @return {@code userId -> displayName} 映射
     */
    public Map<String, String> resolveUserDisplayNames(String tenantId, Collection<String> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Map.of();
        }
        Set<String> uniqueIds = new LinkedHashSet<>();
        for (String id : userIds) {
            if (id != null && !id.isBlank()) {
                uniqueIds.add(id.trim());
            }
        }
        if (uniqueIds.isEmpty()) {
            return Map.of();
        }
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("tenantId", tenantId != null && !tenantId.isBlank() ? tenantId : TenantConstants.DEFAULT_TENANT);
            payload.put("userIds", new ArrayList<>(uniqueIds));
            payload.put("roleCodes", List.of());
            payload.put("orgMemberIds", List.of());
            payload.put("orgLeaderIds", List.of());

            String raw = systemClient.post()
                    .uri("/api/v1/system/internal/participants/resolve")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .body(String.class);

            JsonNode data = objectMapper.readTree(raw).path("data");
            if (data.isArray()) {
                Map<String, String> result = new LinkedHashMap<>();
                for (JsonNode item : data) {
                    String uid = item.path("id").asText("");
                    if (uid.isBlank()) {
                        continue;
                    }
                    String dname = item.path("displayName").asText(item.path("username").asText(uid));
                    result.put(uid, dname);
                }
                return result;
            }
        } catch (Exception ex) {
            log.warn("调用系统服务批量解析用户展示名失败: {}", ex.getMessage());
        }
        return Map.of();
    }

    /**
     * 从参与者扩展配置中提取组织展开模式（成员或负责人），缺省为组织全部成员。
     *
     * @param rawExtra 参与者扩展属性对象
     * @return 组织参与者展开模式
     */
    private OrgParticipantMode extractOrgMode(Object rawExtra) {
        if (rawExtra instanceof Map<?, ?> map) {
            return OrgParticipantMode.parseOrDefault(map.get("orgMode"));
        }
        return OrgParticipantMode.MEMBERS;
    }

    /**
     * 从发起人上级规则扩展配置中提取汇报层级并裁剪至 [1, 10]，非法时默认返回 1。
     *
     * @param rawExtra 参与者扩展属性对象
     * @return 向上查找的汇报层级
     */
    private Integer extractLevel(Object rawExtra) {
        if (rawExtra instanceof Map<?, ?> map && map.get("level") != null) {
            try {
                int lv = Integer.parseInt(String.valueOf(map.get("level")).trim());
                return Math.max(1, Math.min(lv, 10));
            } catch (NumberFormatException ex) {
                log.warn("发起人上级领导层级配置非法，已回退为 1: level={}", map.get("level"));
            }
        }
        return 1;
    }

    /**
     * 提取当解析出的负责人恰为发起人本人时是否自动向上递升一级。
     *
     * @param rawExtra 参与者扩展属性对象
     * @return 是否自动向上递升
     */
    private boolean extractEscalateIfStarter(Object rawExtra) {
        if (rawExtra instanceof Map<?, ?> map && map.get("escalateIfStarter") != null) {
            return Boolean.parseBoolean(String.valueOf(map.get("escalateIfStarter")));
        }
        return false;
    }

    /**
     * 将流程实例表单 JSON 文本解析为 JsonNode，供表单人员字段参与者解析复用。
     *
     * @param formDataJson 表单数据 JSON
     * @return 解析后的 JsonNode，空或失败返回 null
     */
    private JsonNode parseFormDataNode(String formDataJson) {
        if (formDataJson == null || formDataJson.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(formDataJson);
        } catch (Exception ex) {
            log.warn("解析实例 formData JSON 失败，无法提取表单人员参与者: {}", ex.getMessage());
            return null;
        }
    }

    /**
     * 从表单 JSON 节点中按字段键名提取用户 ID 列表（兼容数组与逗号分隔字符串）。
     *
     * @param formDataNode 表单数据 JsonNode
     * @param fieldKey     表单字段键名
     * @return 提取的用户 ID 列表
     */
    private List<String> extractFormUserIds(JsonNode formDataNode, String fieldKey) {
        if (formDataNode == null || !formDataNode.isObject() || fieldKey == null || fieldKey.isBlank()) {
            return List.of();
        }
        JsonNode val = formDataNode.get(fieldKey);
        if (val == null || val.isNull()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        if (val.isArray()) {
            for (JsonNode elem : val) {
                if (elem != null && !elem.isNull()) {
                    String s = elem.asText("").trim();
                    if (!s.isBlank()) {
                        result.add(s);
                    }
                }
            }
        } else {
            String raw = val.asText("").trim();
            if (!raw.isBlank()) {
                for (String part : raw.split(",")) {
                    String trimmed = part.trim();
                    if (!trimmed.isBlank()) {
                        result.add(trimmed);
                    }
                }
            }
        }
        return result;
    }

    /**
     * 从配置对象中提取去空后的字符串列表。
     *
     * @param raw 原始配置值
     * @return 字符串列表
     */
    private List<String> extractStringList(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (Object item : list) {
            String s = asString(item);
            if (!s.isBlank()) {
                result.add(s);
            }
        }
        return result;
    }

    /**
     * 将对象安全转换为去首尾空白的字符串，null 时返回空串。
     *
     * @param raw 原始对象
     * @return 去空白字符串
     */
    private String asString(Object raw) {
        return raw != null ? String.valueOf(raw).trim() : "";
    }
}
