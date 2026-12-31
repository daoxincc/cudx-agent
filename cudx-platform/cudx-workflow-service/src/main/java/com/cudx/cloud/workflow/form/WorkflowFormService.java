package com.cudx.cloud.workflow.form;

import com.cudx.cloud.api.workflow.enums.FieldPermission;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.workflow.engine.WorkflowTextNormalizer;
import com.cudx.cloud.workflow.enums.TaskTimeoutAction;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 工作流自定义表单解析、节点权限计算、服务端校验、脱敏与变更对比服务。
 * <p>
 * 同时兼容 v2 栅格排版树形 Schema 与 v1 平铺字段数组，确保发起与审批阶段字段权限严格受控。
 */
@Slf4j
@Component
public class WorkflowFormService {

    private static final String CONFIG_KEY_FIELD_PERMISSIONS = "fieldPermissions";
    /** {@code start} 命名空间被系统元数据占用的保留字段标识（不区分大小写） */
    private static final Set<String> RESERVED_START_FIELD_KEYS = Set.of("starterid", "startername", "title");
    /** {@code start} 命名空间在运行时由系统写入的标准元数据键名（条件表达式引用这些系统字段时放行） */
    private static final Set<String> SYSTEM_START_VARIABLE_KEYS = Set.of("starterId", "starterName", "title");
    /** 合法表单字段标识正则：禁止点号等路径分隔符与空白，避免破坏表达式路径解析 */
    private static final Pattern VALID_FIELD_KEY_PATTERN = Pattern.compile("^[a-zA-Z_][a-zA-Z0-9_-]*$");

    private final ObjectMapper objectMapper;

    public WorkflowFormService(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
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
     * 从表单 Schema JSON 中递归提取全部业务字段定义（兼容 v1 数组与 v2 布局树）。
     *
     * @param formSchemaJson 表单 Schema JSON
     * @return 按展示顺序排列的字段定义列表
     */
    public List<FormFieldDef> extractFieldDefs(String formSchemaJson) {
        List<FormFieldDef> result = new ArrayList<>();
        if (formSchemaJson == null || formSchemaJson.isBlank()) {
            return result;
        }
        try {
            // 启用高精度浮点解析，防止规则边界（如 max: 99.999999999999999）在解析 JSON 树时提前舍入为 double
            JsonNode root = objectMapper.reader()
                    .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                    .readTree(formSchemaJson);
            if (root == null || root.isNull()) {
                return result;
            }
            if (root.isArray()) {
                for (JsonNode item : root) {
                    collectLegacyField(item, result);
                }
            } else if (root.isObject()) {
                JsonNode items = root.get("items");
                if (items != null && items.isArray()) {
                    collectV2Items(items, result);
                }
            }
        } catch (Exception ex) {
            log.warn("解析工作流表单 Schema JSON 失败: {}", ex.getMessage());
        }
        return result;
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
            if (isExplicitEmptyV2Schema(formSchemaJson)) {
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
            validateFieldValue(def, perm, val, true);
            if (safeInput.containsKey(def.field())) {
                sanitized.put(def.field(), normalizeFieldValue(def, val));
            }
        }
        return sanitized;
    }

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
            Object effectiveVal = fieldSubmitted
                    ? submitted.get(def.field())
                    : oldVal;

            if (validateRules) {
                // 仅当本次审批实际提交了该字段时校验小数位数，避免未编辑的存量高精度原值阻断审批
                validateFieldValue(def, perm, effectiveVal, fieldSubmitted);
            }
            if (fieldSubmitted) {
                Object normalizedVal = normalizeFieldValue(def, effectiveVal);
                if (baseFormData != null && baseFormData.containsKey(def.field())) {
                    Object baseVal = normalizeFieldValue(def, baseFormData.get(def.field()));
                    // 若该字段已被其他审批人修改为与当前基线和当前提交值均不同的新值，拒绝覆盖并抛出 409 冲突
                    if (!isEquivalent(oldVal, baseVal) && !isEquivalent(oldVal, normalizedVal)) {
                        // 字段「{0}」已被其他审批人修改，请刷新详情核对最新内容后再提交
                        throw BusinessException.of(WorkflowErrorCode.FORM_FIELD_CONCURRENT_CONFLICT, def.label());
                    }
                }
                if (!isEquivalent(oldVal, normalizedVal)) {
                    merged.put(def.field(), normalizedVal);
                    changes.add(new FormFieldChange(def.field(), def.label(), oldVal, normalizedVal));
                }
            }
        }
        return new FormMergeResult(merged, changes);
    }

    /**
     * 判断表单 Schema JSON 是否为明确声明了 V2 结构（包含 {@code items} 数组）但无任何业务字段的空表单。
     *
     * @param formSchemaJson 表单 Schema JSON
     * @return 为明确空 V2 表单返回 {@code true}
     */
    private boolean isExplicitEmptyV2Schema(String formSchemaJson) {
        if (formSchemaJson == null || formSchemaJson.isBlank()) {
            return false;
        }
        try {
            JsonNode root = objectMapper.readTree(formSchemaJson);
            return root != null && root.isObject() && root.has("items") && root.get("items").isArray();
        } catch (Exception ex) {
            return false;
        }
    }

    /**
     * 发布前校验：检查配置了超时自动通过（{@code AUTO_APPROVE}）的审批节点是否存在发起阶段未强制填写的审批必填字段，
     * 防止到期后自动通过因必填校验失败而与硬截止策略互相阻塞。
     *
     * @param graph          待发布的流程 DAG 图
     * @param formSchemaJson 待发布的表单 Schema JSON
     */
    public void validateAutoApproveRequiredFields(WorkflowGraph graph, String formSchemaJson) {
        if (graph == null || graph.nodes() == null || graph.nodes().isEmpty()) {
            return;
        }
        List<FormFieldDef> fields = extractFieldDefs(formSchemaJson);
        if (fields.isEmpty()) {
            return;
        }
        WorkflowGraph.WorkflowNode startNode = graph.findStartNode();
        String startNodeId = startNode != null ? startNode.id() : null;
        Map<String, FieldPermission> startPerms =
                resolveNodePermissions(graph, startNodeId, fields, FieldPermission.EDIT);

        for (WorkflowGraph.WorkflowNode node : graph.nodes()) {
            if (node == null || !WorkflowNodeType.APPROVAL.name().equalsIgnoreCase(node.type())) {
                continue;
            }
            Map<String, Object> cfg = node.safeConfig();
            TaskTimeoutAction timeoutAction = TaskTimeoutAction.parseOrDefault(cfg.get("timeoutAction"));
            if (timeoutAction != TaskTimeoutAction.AUTO_APPROVE) {
                continue;
            }
            // 仅当启用了超时时长（timeoutHours > 0）时生效
            if (!hasPositiveTimeoutHours(cfg.get("timeoutHours"))) {
                continue;
            }
            Map<String, FieldPermission> nodePerms =
                    resolveNodePermissions(graph, node.id(), fields, FieldPermission.READONLY);
            String nodeDisplay = (node.label() != null && !node.label().isBlank()) ? node.label() : node.id();
            for (FormFieldDef def : fields) {
                FieldPermission approvalPerm = nodePerms.getOrDefault(def.field(), FieldPermission.READONLY);
                boolean requiredAtApproval = approvalPerm == FieldPermission.REQUIRED
                        || (approvalPerm.isWritable() && def.required());
                if (!requiredAtApproval) {
                    continue;
                }
                FieldPermission startPerm = startPerms.getOrDefault(def.field(), FieldPermission.EDIT);
                boolean guaranteedAtStart = startPerm.isWritable()
                        && (startPerm == FieldPermission.REQUIRED || def.required());
                if (!guaranteedAtStart) {
                    // 审批节点【{0}】配置了超时自动通过，但包含发起阶段未强制填写的审批必填字段【{1}】，请调整超时策略或字段权限
                    throw BusinessException.of(
                            WorkflowErrorCode.DEFINITION_APPROVAL_AUTO_APPROVE_REQUIRED_FIELD_CONFLICT,
                            nodeDisplay,
                            def.label()
                    );
                }
            }
        }
    }

    /**
     * 发布前校验表单字段定义：直接遍历原始表单 JSON（在任何 trim 或空字段丢弃之前），
     * 拦截空字段标识、首尾空白、保留变量名、带点号或非法格式、全表单重复字段标识以及空静态选项列表。
     *
     * @param formSchemaJson 待发布的表单 Schema JSON
     */
    public void validateFormSchemaForPublish(String formSchemaJson) {
        if (formSchemaJson == null || formSchemaJson.isBlank()) {
            return;
        }
        try {
            JsonNode root = objectMapper.reader()
                    .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                    .readTree(formSchemaJson);
            Set<String> seenFieldKeys = new LinkedHashSet<>();
            if (root.isObject() && root.has("items") && root.get("items").isArray()) {
                validateRawV2ItemsForPublish(root.get("items"), seenFieldKeys);
            } else if (root.isArray()) {
                for (JsonNode item : root) {
                    validateRawLegacyFieldForPublish(item, seenFieldKeys);
                }
            } else {
                // 无法解析表单配置，请检查后重新发布
                throw BusinessException.of(WorkflowErrorCode.DEFINITION_FORM_SCHEMA_INVALID);
            }
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            log.warn("发布前解析表单配置失败", ex);
            // 无法解析表单配置，请检查后重新发布
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_FORM_SCHEMA_INVALID);
        }
    }

    /**
     * 递归校验原始 V2 表单项树中的所有字段控件（穿透 GRID 与 SECTION，跳过 DIVIDER）。
     *
     * @param items         当前层级表单项数组节点
     * @param seenFieldKeys 已出现字段标识集合（用于全表单唯一性查重）
     */
    private void validateRawV2ItemsForPublish(JsonNode items, Set<String> seenFieldKeys) {
        for (JsonNode item : items) {
            if (item == null || !item.isObject()) {
                continue;
            }
            String widget = text(item, "widget", "").toUpperCase(Locale.ROOT);
            if ("GRID".equals(widget)) {
                JsonNode cols = item.get("cols");
                if (cols != null && cols.isArray()) {
                    for (JsonNode col : cols) {
                        JsonNode colChildren = col != null ? col.get("children") : null;
                        if (colChildren != null && colChildren.isArray()) {
                            validateRawV2ItemsForPublish(colChildren, seenFieldKeys);
                        }
                    }
                }
                continue;
            }
            if ("SECTION".equals(widget)) {
                JsonNode children = item.get("children");
                if (children != null && children.isArray()) {
                    validateRawV2ItemsForPublish(children, seenFieldKeys);
                }
                continue;
            }
            if ("DIVIDER".equals(widget)) {
                continue;
            }
            String effectiveWidget = widget.isBlank() ? "INPUT" : widget;
            validateRawFieldNode(item, effectiveWidget, seenFieldKeys);
        }
    }

    /**
     * 校验旧版扁平数组格式的单个表单字段定义。
     *
     * @param item          单个旧版字段 JSON 节点
     * @param seenFieldKeys 已出现字段标识集合（用于全表单唯一性查重）
     */
    private void validateRawLegacyFieldForPublish(JsonNode item, Set<String> seenFieldKeys) {
        if (item == null || !item.isObject()) {
            return;
        }
        String legacyType = text(item, "type", "text").toLowerCase(Locale.ROOT);
        String widget = switch (legacyType) {
            case "number" -> "NUMBER";
            case "textarea" -> "TEXTAREA";
            case "select" -> "SELECT";
            default -> "INPUT";
        };
        validateRawFieldNode(item, widget, seenFieldKeys);
    }

    /**
     * 校验单个表单字段节点的原始标识（拒绝空标识、首尾空白、保留名、非法字符与重复标识）及静态选项配置。
     *
     * @param item          字段 JSON 节点
     * @param widget        归一化后的控件类型
     * @param seenFieldKeys 已出现字段标识集合
     */
    private void validateRawFieldNode(JsonNode item, String widget, Set<String> seenFieldKeys) {
        String rawField = rawText(item, "field");
        String label = text(item, "label", "");
        String displayLabel = label.isBlank() ? (rawField.isBlank() ? widget : rawField) : label;
        if (rawField.trim().isEmpty()) {
            // 表单控件【{0}】缺少字段标识，请补充后再发布
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_FORM_FIELD_KEY_REQUIRED, displayLabel);
        }
        if (!rawField.equals(rawField.trim()) || !VALID_FIELD_KEY_PATTERN.matcher(rawField).matches()) {
            // 表单字段标识【{0}】格式不合法，仅支持字母、数字、下划线或短横线，且不能包含空白或点号
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_FORM_FIELD_KEY_INVALID, rawField);
        }
        if (RESERVED_START_FIELD_KEYS.contains(rawField.toLowerCase(Locale.ROOT))) {
            // 表单字段标识【{0}】为系统保留变量名，请更换其他标识
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_FORM_FIELD_KEY_RESERVED, rawField);
        }
        if (!seenFieldKeys.add(rawField)) {
            // 表单存在重复的字段标识【{0}】，请确保所有字段标识唯一后再发布
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_FORM_FIELD_KEY_DUPLICATE, rawField);
        }
        validateFieldRulesForPublish(item, widget, displayLabel);
        if (isStaticOptionWidget(widget)) {
            validateRawStaticOptions(item.get("options"), displayLabel);
        }
    }

    /**
     * 按运行时使用的上下限与正则语法检查发布配置，避免实例发起后才发现规则不可用。
     *
     * @param item 包含校验规则和精度设置的字段
     * @param widget 控件类型
     * @param label 字段展示名
     */
    private void validateFieldRulesForPublish(JsonNode item, String widget, String label) {
        JsonNode rules = item.get("rules");
        if (rules == null || rules.isNull()) {
            return;
        }
        boolean number = "NUMBER".equals(widget);
        if (!number && !"INPUT".equals(widget) && !"TEXTAREA".equals(widget)) {
            return;
        }
        BigDecimal min = nullableBigDecimal(rules.get(number ? "min" : "minLength"));
        BigDecimal max = nullableBigDecimal(rules.get(number ? "max" : "maxLength"));
        if (min != null && max != null && min.compareTo(max) > 0) {
            // 表单字段的下限不能超过上限
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_FORM_RANGE_INVALID, label);
        }
        if (number && min != null && max != null) {
            Integer precision = nullableInt(item.path("props").get("precision"));
            // 将下限向正无穷方向取到允许的精度，得到区间内最小的候选值，负数同样适用。
            if (precision != null && precision >= 0 && min.scale() > precision
                    && min.setScale(precision, RoundingMode.CEILING).compareTo(max) > 0) {
                // 表单字段的取值范围内没有符合小数精度的数值
                throw BusinessException.of(WorkflowErrorCode.DEFINITION_FORM_RANGE_PRECISION_CONFLICT, label);
            }
        }
        String pattern = text(rules, "pattern", "");
        if (!number && !pattern.isBlank()) {
            try {
                Pattern.compile(pattern);
            } catch (PatternSyntaxException ex) {
                log.warn("表单字段正则表达式语法无效，原因为 {}", ex.getDescription());
                // 表单字段的正则表达式语法错误
                throw BusinessException.of(WorkflowErrorCode.DEFINITION_FORM_PATTERN_INVALID, label);
            }
        }
    }

    /**
     * 逐项校验静态选项控件（SELECT / RADIO / CHECKBOX）的原始选项值列表（在去重或过滤空项之前）：
     * 拒绝空列表、空选项值、含首尾空格的选项值，以及按条件路由比较口径（忽略大小写）等价冲突的选项值。
     *
     * @param optionsNode  原始 options JSON 节点
     * @param displayLabel 控件展示名（用于报错提示）
     */
    private void validateRawStaticOptions(JsonNode optionsNode, String displayLabel) {
        if (optionsNode == null || !optionsNode.isArray() || optionsNode.isEmpty()) {
            // 表单字段【{0}】至少需要配置一个有效选项，请补充后再发布
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_FORM_STATIC_OPTIONS_REQUIRED, displayLabel);
        }
        Set<String> seenNormalized = new LinkedHashSet<>();
        for (JsonNode opt : optionsNode) {
            String rawVal = "";
            if (opt != null && opt.isObject()) {
                rawVal = rawText(opt, "value");
            } else if (opt != null && opt.isValueNode()) {
                String txt = opt.asText();
                rawVal = txt != null ? txt : "";
            }
            if (rawVal.trim().isEmpty()) {
                // 表单字段【{0}】存在未配置选项值的选项，请补充后再发布
                throw BusinessException.of(WorkflowErrorCode.DEFINITION_FORM_OPTION_VALUE_REQUIRED, displayLabel);
            }
            if (!rawVal.equals(rawVal.trim())) {
                // 表单字段【{0}】的选项值【{1}】不能包含首尾空格
                throw BusinessException.of(
                        WorkflowErrorCode.DEFINITION_FORM_OPTION_VALUE_INVALID,
                        displayLabel,
                        rawVal
                );
            }
            String normalized = WorkflowTextNormalizer.normalizeCaseInsensitive(rawVal);
            if (!seenNormalized.add(normalized)) {
                // 表单字段【{0}】存在重复或仅大小写不同的选项值【{1}】，请确保选项值唯一后再发布
                throw BusinessException.of(
                        WorkflowErrorCode.DEFINITION_FORM_OPTION_VALUE_DUPLICATE,
                        displayLabel,
                        rawVal
                );
            }
        }
    }

    /**
     * 发布前联查条件分支引用的表单字段：仅对可明确解析的 {@code start.<field>} 与 {@code form.<field>} 引用
     * 核对字段是否存在，保留无表单纯编排流程、系统元数据字段（{@code start.starterId}/{@code start.starterName}/{@code start.title}）、
     * 动态节点输出路径（如 {@code ai_1.riskLevel}/{@code http_1.data}）以及历史兼容路径（{@code {{...}}}、带点旧字段与子属性路径）。
     *
     * @param graph          待发布的流程 DAG 图
     * @param formSchemaJson 待发布的表单 Schema JSON
     */
    public void validateConditionFieldReferencesForPublish(WorkflowGraph graph, String formSchemaJson) {
        if (graph == null || graph.nodes() == null || graph.nodes().isEmpty()) {
            return;
        }
        List<FormFieldDef> fields = extractFieldDefs(formSchemaJson);
        // 未配置表单（null / 空白 / 旧版空数组 "[]"）时发起阶段会透传全部外部参数，跳过表单字段存在性联查
        if (fields.isEmpty() && !isExplicitEmptyV2Schema(formSchemaJson)) {
            return;
        }
        Set<String> definedFieldKeys = new LinkedHashSet<>();
        for (FormFieldDef def : fields) {
            if (def.field() != null && !def.field().isBlank()) {
                definedFieldKeys.add(def.field());
            }
        }

        for (WorkflowGraph.WorkflowNode node : graph.nodes()) {
            if (node == null || !WorkflowNodeType.CONDITION.name().equalsIgnoreCase(node.type())) {
                continue;
            }
            Object rawBranches = node.safeConfig().get("branches");
            if (!(rawBranches instanceof List<?> branches) || branches.isEmpty()) {
                continue;
            }
            String nodeDisplay = (node.label() != null && !node.label().isBlank()) ? node.label() : node.id();
            for (Object item : branches) {
                if (!(item instanceof Map<?, ?> branchMap) || Boolean.TRUE.equals(branchMap.get("isDefault"))) {
                    continue;
                }
                Object rawExpr = branchMap.get("expression");
                String expr = rawExpr != null ? String.valueOf(rawExpr).trim() : "";
                if (expr.isEmpty()) {
                    continue;
                }
                String missingField = resolveMissingFormFieldReference(expr, definedFieldKeys);
                if (missingField != null) {
                    Object rawLabel = branchMap.get("label");
                    Object rawId = branchMap.get("id");
                    String branchLabel = (rawLabel != null && !String.valueOf(rawLabel).isBlank())
                            ? String.valueOf(rawLabel).trim()
                            : (rawId != null ? String.valueOf(rawId).trim() : "");
                    // 条件分支节点【{0}】的分支【{1}】引用了不存在的表单字段【{2}】，请同步修改条件表达式或表单字段后再发布
                    throw BusinessException.of(
                            WorkflowErrorCode.DEFINITION_GRAPH_CONDITION_BRANCH_FORM_FIELD_MISSING,
                            nodeDisplay,
                            branchLabel,
                            missingField
                    );
                }
            }
        }
    }

    /**
     * 解析条件表达式是否引用了不存在的表单字段；若为系统字段、动态节点路径、纯根变量或已定义字段（含子属性与历史带点字段），返回 {@code null}。
     *
     * @param rawExpression    原始条件表达式
     * @param definedFieldKeys 当前表单已定义的字段标识集合
     * @return 不存在的表单字段路径名，合法或非表单引用时返回 {@code null}
     */
    private String resolveMissingFormFieldReference(String rawExpression, Set<String> definedFieldKeys) {
        String cleanPath = rawExpression.trim();
        if (cleanPath.startsWith("{{") && cleanPath.endsWith("}}")) {
            cleanPath = cleanPath.substring(2, cleanPath.length() - 2).trim();
        }
        int dotIdx = cleanPath.indexOf('.');
        if (dotIdx <= 0) {
            return null;
        }
        String namespace = cleanPath.substring(0, dotIdx);
        if (!"start".equals(namespace) && !"form".equals(namespace)) {
            return null;
        }
        String remainder = cleanPath.substring(dotIdx + 1).trim();
        if (remainder.isEmpty()) {
            return cleanPath;
        }
        int nextDot = remainder.indexOf('.');
        String firstSegment = nextDot >= 0 ? remainder.substring(0, nextDot) : remainder;
        if ("start".equals(namespace) && SYSTEM_START_VARIABLE_KEYS.contains(firstSegment)) {
            return null;
        }
        // 兼容普通字段、历史带点字段（如 cost.total）及已有字段的嵌套子属性动态访问（如 approver.id）
        if (definedFieldKeys.contains(remainder) || definedFieldKeys.contains(firstSegment)) {
            return null;
        }
        return remainder;
    }

    /**
     * 读取 JSON 节点指定属性的原始文本（保留首尾空白），缺失或为 null 时返回空字符串。
     *
     * @param node 父级 JSON 节点
     * @param key  目标属性名
     * @return 原始文本值
     */
    private String rawText(JsonNode node, String key) {
        JsonNode child = node.get(key);
        if (child == null || child.isNull()) {
            return "";
        }
        String str = child.asText();
        return str != null ? str : "";
    }

    /**
     * 发布前校验：检查表单中所有静态选项控件（SELECT / RADIO / CHECKBOX）均至少配置了一个有效选项，
     * 防止空选项列表被发布后导致表单无法合法选择或绕过选项校验。
     *
     * @param formSchemaJson 待发布的表单 Schema JSON
     */
    public void validateStaticOptionDefinitionsForPublish(String formSchemaJson) {
        List<FormFieldDef> fields = extractFieldDefs(formSchemaJson);
        for (FormFieldDef def : fields) {
            if (isStaticOptionWidget(def.widget()) && def.options().isEmpty()) {
                // 表单字段【{0}】至少需要配置一个有效选项，请补充后再发布
                throw BusinessException.of(WorkflowErrorCode.DEFINITION_FORM_STATIC_OPTIONS_REQUIRED, def.label());
            }
        }
    }

    /**
     * 判断节点配置的超时时长是否为正数。
     *
     * @param rawTimeoutHours 原始超时小时数配置
     * @return 大于 0 返回 {@code true}
     */
    private boolean hasPositiveTimeoutHours(Object rawTimeoutHours) {
        if (rawTimeoutHours == null) {
            return false;
        }
        if (rawTimeoutHours instanceof Number num) {
            double val = num.doubleValue();
            return Double.isFinite(val) && val > 0;
        }
        BigDecimal parsed = parseBigDecimalSafe(String.valueOf(rawTimeoutHours));
        return parsed != null && parsed.compareTo(BigDecimal.ZERO) > 0;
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
     * 校验单个表单字段值是否满足必填、数值范围、小数精度、静态选项、长度及正则表达式约束。
     *
     * @param def               表单字段定义
     * @param perm              当前节点对该字段的有效权限
     * @param val               待校验的字段值
     * @param validatePrecision 是否校验数字小数位数上限（发起或本次主动编辑时为 true，未编辑存量原值为 false）
     */
    private void validateFieldValue(FormFieldDef def, FieldPermission perm, Object val, boolean validatePrecision) {
        boolean mustFill = perm == FieldPermission.REQUIRED || def.required();
        boolean empty = isEmptyValue(val);
        if (mustFill && empty) {
            if (def.requiredMessage() != null && !def.requiredMessage().isBlank()) {
                // 自定义必填校验提示：{0}
                throw BusinessException.of(WorkflowErrorCode.FORM_FIELD_CUSTOM_ERROR, def.requiredMessage());
            }
            // 请填写「{0}」
            throw BusinessException.of(WorkflowErrorCode.FORM_FIELD_REQUIRED, def.label());
        }
        if (empty) {
            return;
        }

        if ("NUMBER".equalsIgnoreCase(def.widget())) {
            BigDecimal num = normalizeNumber(val, def.label());
            if (validatePrecision && def.precision() != null && def.precision() >= 0) {
                int actualScale = Math.max(0, num.stripTrailingZeros().scale());
                if (actualScale > def.precision()) {
                    if (def.precision() == 0) {
                        // 「{0}」必须为整数
                        throw BusinessException.of(WorkflowErrorCode.FORM_FIELD_INTEGER_REQUIRED, def.label());
                    }
                    // 「{0}」最多允许 {1} 位小数
                    throw BusinessException.of(
                            WorkflowErrorCode.FORM_FIELD_PRECISION_EXCEEDED,
                            def.label(),
                            def.precision()
                    );
                }
            }
            if (def.min() != null && num.compareTo(def.min()) < 0) {
                // 「{0}」不能小于 {1}
                throw BusinessException.of(
                        WorkflowErrorCode.FORM_FIELD_MIN_VALUE,
                        def.label(),
                        def.min().stripTrailingZeros().toPlainString()
                );
            }
            if (def.max() != null && num.compareTo(def.max()) > 0) {
                // 「{0}」不能大于 {1}
                throw BusinessException.of(
                        WorkflowErrorCode.FORM_FIELD_MAX_VALUE,
                        def.label(),
                        def.max().stripTrailingZeros().toPlainString()
                );
            }
            return;
        }

        if (isStaticOptionWidget(def.widget()) && (def.hasStaticOptionsConfig() || !def.options().isEmpty())) {
            validateStaticOptions(def, val);
            return;
        }

        if (val instanceof CharSequence seq) {
            String str = seq.toString().trim();
            if (def.minLength() != null && str.length() < def.minLength()) {
                // 「{0}」长度不能少于 {1} 个字符
                throw BusinessException.of(WorkflowErrorCode.FORM_FIELD_MIN_LENGTH, def.label(), def.minLength());
            }
            if (def.maxLength() != null && str.length() > def.maxLength()) {
                // 「{0}」长度不能超过 {1} 个字符
                throw BusinessException.of(WorkflowErrorCode.FORM_FIELD_MAX_LENGTH, def.label(), def.maxLength());
            }
            if (def.pattern() != null && !def.pattern().isBlank()) {
                try {
                    if (!Pattern.compile(def.pattern()).matcher(str).matches()) {
                        if (def.patternMessage() != null && !def.patternMessage().isBlank()) {
                            // 自定义格式校验提示：{0}
                            throw BusinessException.of(WorkflowErrorCode.FORM_FIELD_CUSTOM_ERROR, def.patternMessage());
                        }
                        // 「{0}」格式不正确
                        throw BusinessException.of(WorkflowErrorCode.FORM_FIELD_PATTERN_INVALID, def.label());
                    }
                } catch (PatternSyntaxException ex) {
                    log.warn("工作流表单字段正则表达式语法无效: field={}, reason={}", def.field(), ex.getMessage());
                }
            }
        }
    }

    /**
     * 判断控件类型是否属于在表单 Schema 内声明静态选项列表的控件（动态字典与人员选择不走静态选项校验）。
     *
     * @param widget 控件类型名称
     * @return 为 SELECT / RADIO / CHECKBOX 返回 {@code true}
     */
    private boolean isStaticOptionWidget(String widget) {
        return "SELECT".equalsIgnoreCase(widget)
                || "RADIO".equalsIgnoreCase(widget)
                || "CHECKBOX".equalsIgnoreCase(widget);
    }

    /**
     * 校验静态选项控件（SELECT / RADIO / CHECKBOX）的提交值是否全部属于当前版本声明的选项值集合。
     *
     * @param def 字段定义
     * @param val 非空的待校验字段值
     */
    private void validateStaticOptions(FormFieldDef def, Object val) {
        Set<String> allowed = new LinkedHashSet<>(def.options());
        boolean isMulti = "CHECKBOX".equalsIgnoreCase(def.widget()) || def.multiple();
        if (isMulti) {
            if (!(val instanceof Collection<?> col)) {
                // 「{0}」包含无效选项，请重新选择
                throw BusinessException.of(WorkflowErrorCode.FORM_FIELD_OPTION_INVALID, def.label());
            }
            for (Object item : col) {
                if (item == null || !allowed.contains(String.valueOf(item))) {
                    // 「{0}」包含无效选项，请重新选择
                    throw BusinessException.of(WorkflowErrorCode.FORM_FIELD_OPTION_INVALID, def.label());
                }
            }
            return;
        }
        if (val instanceof Collection<?> || val instanceof Map<?, ?>) {
            // 「{0}」包含无效选项，请重新选择
            throw BusinessException.of(WorkflowErrorCode.FORM_FIELD_OPTION_INVALID, def.label());
        }
        if (!allowed.contains(String.valueOf(val))) {
            // 「{0}」包含无效选项，请重新选择
            throw BusinessException.of(WorkflowErrorCode.FORM_FIELD_OPTION_INVALID, def.label());
        }
    }

    /**
     * 将表单字段值规范化为约定存储类型（数字字段统一归一化为有限数值对象，杜绝非有限值或字符串落库）。
     *
     * @param def 表单字段定义
     * @param val 原始字段值
     * @return 规范化后的字段值
     */
    private Object normalizeFieldValue(FormFieldDef def, Object val) {
        if (isEmptyValue(val)) {
            return val;
        }
        if ("NUMBER".equalsIgnoreCase(def.widget())) {
            return normalizeNumber(val, def.label());
        }
        return val;
    }

    /**
     * 将数字字段值解析并规范化为有限 {@link BigDecimal}，拒绝 {@code NaN}、无穷大、超大指数溢出及非法数字字符串。
     *
     * @param val   原始字段值
     * @param label 字段展示名称（用于报错提示）
     * @return 有限十进制数值对象
     */
    private BigDecimal normalizeNumber(Object val, String label) {
        if (val instanceof Number number) {
            BigDecimal converted = toBigDecimalOrNull(number);
            if (converted == null || !Double.isFinite(converted.doubleValue())) {
                // 「{0}」必须为有效数字
                throw BusinessException.of(WorkflowErrorCode.FORM_FIELD_NUMBER_INVALID, label);
            }
            return converted;
        }
        String trimmed = String.valueOf(val).trim();
        BigDecimal parsed = parseBigDecimalSafe(trimmed);
        if (parsed == null) {
            // 「{0}」必须为有效数字
            throw BusinessException.of(WorkflowErrorCode.FORM_FIELD_NUMBER_INVALID, label);
        }
        return parsed;
    }

    /**
     * 将任意有限 {@link Number} 安全转换为 {@link BigDecimal}（非有限浮点返回 {@code null}）。
     *
     * @param number 原始数值对象
     * @return 对应的十进制数值对象，非有限或不支持时返回 null
     */
    private BigDecimal toBigDecimalOrNull(Number number) {
        if (number == null) {
            return null;
        }
        if (number instanceof BigDecimal bd) {
            return Double.isFinite(bd.doubleValue()) ? bd : null;
        }
        if (number instanceof BigInteger bi) {
            BigDecimal bd = new BigDecimal(bi);
            return Double.isFinite(bd.doubleValue()) ? bd : null;
        }
        if (number instanceof Byte || number instanceof Short || number instanceof Integer || number instanceof Long) {
            return BigDecimal.valueOf(number.longValue());
        }
        double d = number.doubleValue();
        return Double.isFinite(d) ? BigDecimal.valueOf(d) : null;
    }

    /**
     * 判断表单字段值是否为空（兼容 null、空白字符串、空集合与空 Map）。
     *
     * @param val 待判断的字段值
     * @return 为空返回 true，否则返回 false
     */
    private boolean isEmptyValue(Object val) {
        if (val == null) {
            return true;
        }
        if (val instanceof CharSequence seq) {
            return seq.toString().trim().isEmpty();
        }
        if (val instanceof Collection<?> col) {
            return col.isEmpty();
        }
        if (val instanceof Map<?, ?> map) {
            return map.isEmpty();
        }
        return false;
    }

    /**
     * 判断两个表单字段值在语义上是否等价（用于只读字段防篡改比对）。
     *
     * @param a 第一个字段值
     * @param b 第二个字段值
     * @return 语义等价返回 true，否则返回 false
     */
    private boolean isEquivalent(Object a, Object b) {
        if (Objects.equals(a, b)) {
            return true;
        }
        if (isEmptyValue(a) && isEmptyValue(b)) {
            return true;
        }
        if (a instanceof Number n1 && b instanceof Number n2) {
            BigDecimal d1 = toBigDecimalOrNull(n1);
            BigDecimal d2 = toBigDecimalOrNull(n2);
            if (d1 != null && d2 != null) {
                return d1.compareTo(d2) == 0;
            }
            return Double.compare(n1.doubleValue(), n2.doubleValue()) == 0;
        }
        return false;
    }

    /**
     * 从流程节点配置中提取原始的字段权限映射表。
     *
     * @param graph  流程 DAG 图
     * @param nodeId 目标节点 ID
     * @return 字段标识到原始权限名称的映射，未配置时返回空 Map
     */
    @SuppressWarnings("unchecked")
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
     * 递归解析 V2 结构化表单项（展平栅格 GRID 与分组 SECTION，跳过分割线 DIVIDER）。
     *
     * @param items  当前层级的表单项 JSON 数组节点
     * @param target 收集解析结果的字段定义列表
     */
    private void collectV2Items(JsonNode items, List<FormFieldDef> target) {
        for (JsonNode item : items) {
            if (item == null || !item.isObject()) {
                continue;
            }
            String widget = text(item, "widget", "").toUpperCase(Locale.ROOT);
            if ("GRID".equals(widget)) {
                JsonNode cols = item.get("cols");
                if (cols != null && cols.isArray()) {
                    for (JsonNode col : cols) {
                        JsonNode colChildren = col.get("children");
                        if (colChildren != null && colChildren.isArray()) {
                            collectV2Items(colChildren, target);
                        }
                    }
                }
            } else if ("SECTION".equals(widget)) {
                JsonNode children = item.get("children");
                if (children != null && children.isArray()) {
                    collectV2Items(children, target);
                }
            } else if ("DIVIDER".equals(widget)) {
                continue;
            } else {
                String field = text(item, "field", "");
                if (field.isBlank()) {
                    continue;
                }
                String label = text(item, "label", field);
                JsonNode rules = item.get("rules");
                boolean required = rules != null && rules.path("required").asBoolean(false);
                String requiredMsg = rules != null ? text(rules, "requiredMessage", "") : "";
                Integer minLen = rules != null ? nullableInt(rules.get("minLength")) : null;
                Integer maxLen = rules != null ? nullableInt(rules.get("maxLength")) : null;
                BigDecimal min = rules != null ? nullableBigDecimal(rules.get("min")) : null;
                BigDecimal max = rules != null ? nullableBigDecimal(rules.get("max")) : null;
                String pattern = rules != null ? text(rules, "pattern", "") : "";
                String patternMsg = rules != null ? text(rules, "patternMessage", "") : "";
                boolean multiple = item.path("multiple").asBoolean(false);
                JsonNode optionsNode = item.get("options");
                boolean hasStaticOptionsConfig = optionsNode != null && optionsNode.isArray();
                List<String> options = extractStaticOptionValues(optionsNode);
                JsonNode propsNode = item.get("props");
                Integer precision = propsNode != null && propsNode.isObject()
                        ? nullableInt(propsNode.get("precision"))
                        : null;
                target.add(new FormFieldDef(
                        field, label, widget.isBlank() ? "INPUT" : widget,
                        required, requiredMsg, minLen, maxLen, min, max, pattern, patternMsg,
                        multiple, options, hasStaticOptionsConfig, precision));
            }
        }
    }

    /**
     * 解析旧版扁平数组格式的表单字段定义并转换为统一 {@link FormFieldDef}。
     *
     * @param item   旧版单个字段 JSON 节点
     * @param target 收集解析结果的字段定义列表
     */
    private void collectLegacyField(JsonNode item, List<FormFieldDef> target) {
        if (item == null || !item.isObject()) {
            return;
        }
        String field = text(item, "field", "");
        if (field.isBlank()) {
            return;
        }
        String label = text(item, "label", field);
        String legacyType = text(item, "type", "text").toLowerCase(Locale.ROOT);
        String widget = switch (legacyType) {
            case "number" -> "NUMBER";
            case "textarea" -> "TEXTAREA";
            case "select" -> "SELECT";
            default -> "INPUT";
        };
        boolean required = item.path("required").asBoolean(false);
        boolean multiple = item.path("multiple").asBoolean(false);
        JsonNode optionsNode = item.get("options");
        boolean hasStaticOptionsConfig = optionsNode != null && optionsNode.isArray();
        List<String> options = extractStaticOptionValues(optionsNode);
        target.add(new FormFieldDef(
                field, label, widget, required, "", null, null, null, null, "", "",
                multiple, options, hasStaticOptionsConfig));
    }

    /**
     * 从字段定义的 {@code options} 数组节点中提取静态选项值列表（兼容 V2 对象数组与 V1 字符串数组，自动过滤空白选项值）。
     *
     * @param optionsNode 选项 JSON 数组节点
     * @return 去重保序的有效选项值列表
     */
    private List<String> extractStaticOptionValues(JsonNode optionsNode) {
        if (optionsNode == null || !optionsNode.isArray() || optionsNode.isEmpty()) {
            return List.of();
        }
        Set<String> values = new LinkedHashSet<>();
        for (JsonNode opt : optionsNode) {
            if (opt == null || opt.isNull()) {
                continue;
            }
            String extracted = null;
            if (opt.isObject()) {
                JsonNode valNode = opt.get("value");
                if (valNode != null && !valNode.isNull()) {
                    extracted = valNode.asText();
                }
            } else if (opt.isValueNode()) {
                extracted = opt.asText();
            }
            if (extracted != null && !extracted.isBlank()) {
                values.add(extracted);
            }
        }
        return values.isEmpty() ? List.of() : List.copyOf(values);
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

    /**
     * 安全读取 JSON 节点指定文本字段并去除首尾空白，缺失时返回默认值。
     *
     * @param node         父级 JSON 节点
     * @param key          目标属性名
     * @param defaultValue 缺失或为空时的默认值
     * @return 去除首尾空白后的文本值或默认值
     */
    private String text(JsonNode node, String key, String defaultValue) {
        JsonNode child = node.get(key);
        if (child == null || child.isNull()) {
            return defaultValue;
        }
        String str = child.asText();
        return str != null ? str.trim() : defaultValue;
    }

    /**
     * 安全读取可空整型 JSON 节点，空白或非法数字返回 {@code null}。
     *
     * @param node 目标 JSON 节点
     * @return 解析得到的整数，为空或非法时返回 null
     */
    private Integer nullableInt(JsonNode node) {
        if (node == null || node.isNull() || node.asText().isBlank()) {
            return null;
        }
        return node.isNumber() ? node.asInt() : parseIntSafe(node.asText());
    }

    /**
     * 安全读取可空高精度数值 JSON 节点，空白、非有限值或非法数字返回 {@code null}。
     *
     * @param node 目标 JSON 节点
     * @return 解析得到的有限十进制数值，为空或非法时返回 null
     */
    private BigDecimal nullableBigDecimal(JsonNode node) {
        if (node == null || node.isNull() || node.asText().isBlank()) {
            return null;
        }
        if (node.isNumber()) {
            BigDecimal val = node.decimalValue();
            return Double.isFinite(val.doubleValue()) ? val : null;
        }
        return parseBigDecimalSafe(node.asText());
    }

    /**
     * 安全解析整数字符串，格式异常时返回 {@code null}。
     *
     * @param raw 原始整数字符串
     * @return 解析得到的整数，格式非法时返回 null
     */
    private Integer parseIntSafe(String raw) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /**
     * 安全解析有限十进制数字字符串，拒绝 {@code NaN}、无穷大、超大指数溢出与非法格式。
     *
     * @param raw 原始数字字符串
     * @return 解析得到的有限十进制数值，格式非法或溢出时返回 null
     */
    private BigDecimal parseBigDecimalSafe(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        try {
            // 先校验可表示为有限双精度量级，防止 NaN/Infinity 及超大指数字符串引发精度计算风险
            double d = Double.parseDouble(trimmed);
            if (!Double.isFinite(d)) {
                return null;
            }
            return new BigDecimal(trimmed);
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
