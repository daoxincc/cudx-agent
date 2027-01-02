package com.cudx.cloud.workflow.form;

import com.cudx.cloud.api.workflow.enums.FieldPermission;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工作流自定义表单解析、节点权限计算、服务端校验、脱敏与变更对比服务。
 * <p>
 * 作为表单领域统一门面，将 Schema 解析、发布前校验与运行时值校验分别委托给
 * {@link WorkflowFormSchemaParser}、{@link WorkflowFormPublishValidator} 与 {@link WorkflowFormValueValidator}，
 * 自身聚焦节点权限计算、字段脱敏以及发起/审批阶段的数据合并编排。
 */
@Component
public class WorkflowFormService {

    private static final String CONFIG_KEY_FIELD_PERMISSIONS = "fieldPermissions";

    private final WorkflowFormSchemaParser schemaParser;
    private final WorkflowFormPublishValidator publishValidator;
    private final WorkflowFormValueValidator valueValidator;

    /**
     * 构造方法，初始化表单解析、发布校验与运行时值校验协作者。
     *
     * @param objectMapper Jackson 对象映射器
     */
    public WorkflowFormService(ObjectMapper objectMapper) {
        this.schemaParser = new WorkflowFormSchemaParser(objectMapper);
        this.publishValidator = new WorkflowFormPublishValidator(this.schemaParser);
        this.valueValidator = new WorkflowFormValueValidator();
    }

    /**
     * 审批节点表单合并与变更比对结果。
     *
     * @param mergedFormData 合并后的最新表单数据
     * @param changes        本次审批产生的字段变更清单
     */
    public record FormMergeResult(
            Map<String, Object> mergedFormData,
            List<FormFieldChange> changes
    ) {}

    /**
     * 审批节点表单合并与校验命令。
     *
     * @param formSchemaJson  发布版本的表单 Schema JSON
     * @param graph           发布版本的流程 DAG 图
     * @param nodeId          当前审批节点 ID
     * @param currentFormData 实例当前已保存的表单数据
     * @param submitted       审批人提交的表单数据增量（可为 null）
     * @param validateRules   是否执行校验（同意时为 true，驳回时为 false）
     * @param baseFormData    审批人编辑前看到的对应字段基线原值（可为 null；用于会签并发修改同一字段时检测冲突）
     */
    public record ApprovalFormMergeCommand(
            String formSchemaJson,
            WorkflowGraph graph,
            String nodeId,
            Map<String, Object> currentFormData,
            Map<String, Object> submitted,
            boolean validateRules,
            Map<String, Object> baseFormData
    ) {
        /**
         * 兼容历史 6 参数构造器（不携带基线原值）。
         *
         * @param formSchemaJson  发布版本的表单 Schema JSON
         * @param graph           发布版本的流程 DAG 图
         * @param nodeId          当前审批节点 ID
         * @param currentFormData 实例当前已保存的表单数据
         * @param submitted       审批人提交的表单数据增量
         * @param validateRules   是否执行校验
         */
        public ApprovalFormMergeCommand(
                String formSchemaJson,
                WorkflowGraph graph,
                String nodeId,
                Map<String, Object> currentFormData,
                Map<String, Object> submitted,
                boolean validateRules
        ) {
            this(formSchemaJson, graph, nodeId, currentFormData, submitted, validateRules, null);
        }
    }

    /**
     * 从表单 Schema JSON 中递归提取全部业务字段定义（兼容 v1 数组与 v2 布局树）。
     *
     * @param formSchemaJson 表单 Schema JSON
     * @return 按展示顺序排列的字段定义列表
     */
    public List<FormFieldDef> extractFieldDefs(String formSchemaJson) {
        return schemaParser.extractFieldDefs(formSchemaJson);
    }

    /**
     * 计算指定节点的完整字段权限映射。
     *
     * @param graph       流程 DAG 图
     * @param nodeId      目标节点 ID（可为 null，为 null 时全部使用默认权限）
     * @param fields      表单字段定义列表
     * @param defaultPerm 未显式配置时的默认权限
     * @return 字段标识 -> 有效权限映射
     */
    public Map<String, FieldPermission> resolveNodePermissions(
            WorkflowGraph graph,
            String nodeId,
            List<FormFieldDef> fields,
            FieldPermission defaultPerm
    ) {
        Map<String, String> rawPerms = extractRawNodePermissions(graph, nodeId);
        Map<String, FieldPermission> resolved = new LinkedHashMap<>();
        for (FormFieldDef def : fields) {
            FieldPermission perm = FieldPermission.parseOrDefault(rawPerms.get(def.field()), defaultPerm);
            resolved.put(def.field(), perm);
        }
        return resolved;
    }

    /**
     * 解析开始节点的字段权限映射（未配置字段默认可编辑）。
     *
     * @param formSchemaJson 表单 Schema JSON
     * @param graph          流程 DAG 图
     * @return 字段标识 -> 权限名称映射
     */
    public Map<String, String> resolveStartPermissionNames(String formSchemaJson, WorkflowGraph graph) {
        List<FormFieldDef> fields = extractFieldDefs(formSchemaJson);
        WorkflowGraph.WorkflowNode startNode = graph != null ? graph.findStartNode() : null;
        String startNodeId = startNode != null ? startNode.id() : null;
        Map<String, FieldPermission> perms = resolveNodePermissions(graph, startNodeId, fields, FieldPermission.EDIT);
        return toNameMap(perms);
    }

    /**
     * 解析指定节点的字段权限名称映射（用于返回给前端渲染器）。
     *
     * @param formSchemaJson 表单 Schema JSON
     * @param graph          流程 DAG 图
     * @param nodeId         节点 ID（为空时视为只读查看态）
     * @param defaultPerm    未配置时的默认权限
     * @return 字段标识 -> 权限名称映射
     */
    public Map<String, String> resolvePermissionNames(
            String formSchemaJson,
            WorkflowGraph graph,
            String nodeId,
            FieldPermission defaultPerm
    ) {
        List<FormFieldDef> fields = extractFieldDefs(formSchemaJson);
        Map<String, FieldPermission> perms = resolveNodePermissions(graph, nodeId, fields, defaultPerm);
        return toNameMap(perms);
    }

    /**
     * 发起流程时按开始节点权限白名单过滤并执行服务端表单校验。
     *
     * @param formSchemaJson 发布版本的表单 Schema JSON
     * @param graph          发布版本的流程 DAG 图
     * @param submitted      前端提交的原始表单数据
     * @return 经过权限过滤与校验后的安全表单数据
     */
    public Map<String, Object> filterAndValidateForStart(
            String formSchemaJson,
            WorkflowGraph graph,
            Map<String, Object> submitted
    ) {
        List<FormFieldDef> fields = extractFieldDefs(formSchemaJson);
        Map<String, Object> safeInput = submitted != null ? submitted : Map.of();
        if (fields.isEmpty()) {
            // 明确配置了 V2 空表单（如切版后删除了全部业务字段）时丢弃所有旧字段；未配置表单的纯编排流程仍允许透传自定义参数
            if (schemaParser.isExplicitEmptyV2Schema(formSchemaJson)) {
                return new LinkedHashMap<>();
            }
            return new LinkedHashMap<>(safeInput);
        }

        WorkflowGraph.WorkflowNode startNode = graph != null ? graph.findStartNode() : null;
        String startNodeId = startNode != null ? startNode.id() : null;
        Map<String, FieldPermission> perms = resolveNodePermissions(graph, startNodeId, fields, FieldPermission.EDIT);

        Map<String, Object> sanitized = new LinkedHashMap<>();
        for (FormFieldDef def : fields) {
            FieldPermission perm = perms.getOrDefault(def.field(), FieldPermission.EDIT);
            if (!perm.isWritable()) {
                continue;
            }
            Object val = safeInput.get(def.field());
            valueValidator.validateFieldValue(def, perm, val, true);
            if (safeInput.containsKey(def.field())) {
                sanitized.put(def.field(), valueValidator.normalizeFieldValue(def, val));
            }
        }
        return sanitized;
    }

    /**
     * 审批节点提交表单修改时，按节点权限白名单合并、校验并计算字段变更留痕。
     *
     * @param command 审批表单合并与校验命令
     * @return 合并后的表单数据与字段变更清单
     */
    public FormMergeResult mergeAndValidateForApproval(ApprovalFormMergeCommand command) {
        String formSchemaJson = command.formSchemaJson();
        WorkflowGraph graph = command.graph();
        String nodeId = command.nodeId();
        Map<String, Object> currentFormData = command.currentFormData();
        Map<String, Object> submitted = command.submitted();
        Map<String, Object> baseFormData = command.baseFormData();
        boolean validateRules = command.validateRules();
        Map<String, Object> merged = currentFormData != null
                ? new LinkedHashMap<>(currentFormData)
                : new LinkedHashMap<>();
        List<FormFieldChange> changes = new ArrayList<>();
        List<FormFieldDef> fields = extractFieldDefs(formSchemaJson);
        if (fields.isEmpty()) {
            return new FormMergeResult(merged, changes);
        }

        WorkflowGraph.WorkflowNode targetNode = graph != null ? graph.findNode(nodeId) : null;
        FieldPermission defaultPerm = (targetNode != null
                && WorkflowNodeType.START.name().equalsIgnoreCase(targetNode.type()))
                ? FieldPermission.EDIT
                : FieldPermission.READONLY;
        Map<String, FieldPermission> perms = resolveNodePermissions(graph, nodeId, fields, defaultPerm);
        boolean hasSubmission = submitted != null && !submitted.isEmpty();

        for (FormFieldDef def : fields) {
            FieldPermission perm = perms.getOrDefault(def.field(), defaultPerm);
            if (!perm.isWritable()) {
                continue;
            }
            Object oldVal = merged.get(def.field());
            boolean fieldSubmitted = hasSubmission && submitted.containsKey(def.field());
            Object effectiveVal = fieldSubmitted ? submitted.get(def.field()) : oldVal;

            if (validateRules) {
                // 仅当本次审批实际提交了该字段时校验小数位数，避免未编辑的存量高精度原值阻断审批
                valueValidator.validateFieldValue(def, perm, effectiveVal, fieldSubmitted);
            }
            if (fieldSubmitted) {
                Object normalizedVal = valueValidator.normalizeFieldValue(def, effectiveVal);
                if (baseFormData != null && baseFormData.containsKey(def.field())) {
                    Object baseVal = valueValidator.normalizeFieldValue(def, baseFormData.get(def.field()));
                    // 若该字段已被其他审批人修改为与当前基线和当前提交值均不同的新值，拒绝覆盖并抛出 409 冲突
                    if (!valueValidator.isEquivalent(oldVal, baseVal)
                            && !valueValidator.isEquivalent(oldVal, normalizedVal)) {
                        // 字段「{0}」已被其他审批人修改，请刷新详情核对最新内容后再提交
                        throw BusinessException.of(WorkflowErrorCode.FORM_FIELD_CONCURRENT_CONFLICT, def.label());
                    }
                }
                if (!valueValidator.isEquivalent(oldVal, normalizedVal)) {
                    merged.put(def.field(), normalizedVal);
                    changes.add(new FormFieldChange(def.field(), def.label(), oldVal, normalizedVal));
                }
            }
        }
        return new FormMergeResult(merged, changes);
    }

    /**
     * 发布前校验：检查配置了超时自动通过（{@code AUTO_APPROVE}）的审批节点是否存在发起阶段未强制填写的审批必填字段。
     *
     * @param graph          待发布的流程 DAG 图
     * @param formSchemaJson 待发布的表单 Schema JSON
     */
    public void validateAutoApproveRequiredFields(WorkflowGraph graph, String formSchemaJson) {
        publishValidator.validateAutoApproveRequiredFields(graph, formSchemaJson, this::resolveNodePermissions);
    }

    /**
     * 发布前校验表单字段定义（字段标识、保留名、重复性、规则区间、正则与静态选项）。
     *
     * @param formSchemaJson 待发布的表单 Schema JSON
     */
    public void validateFormSchemaForPublish(String formSchemaJson) {
        publishValidator.validateFormSchemaForPublish(formSchemaJson);
    }

    /**
     * 发布前联查条件分支引用的表单字段是否存在。
     *
     * @param graph          待发布的流程 DAG 图
     * @param formSchemaJson 待发布的表单 Schema JSON
     */
    public void validateConditionFieldReferencesForPublish(WorkflowGraph graph, String formSchemaJson) {
        publishValidator.validateConditionFieldReferencesForPublish(graph, formSchemaJson);
    }

    /**
     * 发布前校验：检查表单中所有静态选项控件均至少配置了一个有效选项。
     *
     * @param formSchemaJson 待发布的表单 Schema JSON
     */
    public void validateStaticOptionDefinitionsForPublish(String formSchemaJson) {
        publishValidator.validateStaticOptionDefinitionsForPublish(formSchemaJson);
    }

    /**
     * 根据字段权限对表单数据进行脱敏，移除所有 HIDDEN 权限字段。
     *
     * @param formData    原始表单数据
     * @param permissions 权限名称映射
     * @return 脱敏后的表单数据副本
     */
    public Map<String, Object> maskHiddenFields(Map<String, Object> formData, Map<String, String> permissions) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (formData == null || formData.isEmpty()) {
            return result;
        }
        for (Map.Entry<String, Object> entry : formData.entrySet()) {
            String perm = permissions != null ? permissions.get(entry.getKey()) : null;
            if (!FieldPermission.HIDDEN.name().equalsIgnoreCase(perm)) {
                result.put(entry.getKey(), entry.getValue());
            }
        }
        return result;
    }

    /**
     * 从流程节点配置中提取原始的字段权限映射表。
     *
     * @param graph  流程 DAG 图
     * @param nodeId 目标节点 ID
     * @return 字段标识到原始权限名称的映射，未配置时返回空 Map
     */
    private Map<String, String> extractRawNodePermissions(WorkflowGraph graph, String nodeId) {
        if (graph == null || nodeId == null || nodeId.isBlank()) {
            return Map.of();
        }
        WorkflowGraph.WorkflowNode node = graph.findNode(nodeId);
        if (node == null || node.config() == null) {
            return Map.of();
        }
        Object raw = node.config().get(CONFIG_KEY_FIELD_PERMISSIONS);
        if (!(raw instanceof Map<?, ?> map)) {
            return Map.of();
        }
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                result.put(String.valueOf(entry.getKey()), String.valueOf(entry.getValue()));
            }
        }
        return result;
    }

    /**
     * 将字段权限枚举映射转换为字符串名称映射，便于前端消费。
     *
     * @param perms 字段标识到权限枚举的映射
     * @return 字段标识到权限枚举名称的映射
     */
    private Map<String, String> toNameMap(Map<String, FieldPermission> perms) {
        Map<String, String> map = new LinkedHashMap<>();
        for (Map.Entry<String, FieldPermission> entry : perms.entrySet()) {
            map.put(entry.getKey(), entry.getValue().name());
        }
        return map;
    }
}
