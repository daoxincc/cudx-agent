package com.cudx.cloud.workflow.form;

import com.cudx.cloud.api.workflow.enums.FieldPermission;
import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.workflow.support.WorkflowTextNormalizer;
import com.cudx.cloud.workflow.engine.model.WorkflowGraph;
import com.cudx.cloud.workflow.enums.TaskTimeoutAction;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 工作流表单发布前校验器。
 * <p>
 * 负责在流程定义发布阶段校验表单 Schema 字段合法性、规则区间与精度一致性、
 * 静态选项完整性、超时自动通过与必填字段冲突，以及条件分支对表单字段的引用一致性。
 */
@Slf4j
final class WorkflowFormPublishValidator {

    /** {@code start} 命名空间被系统元数据占用的保留字段标识（不区分大小写） */
    private static final Set<String> RESERVED_START_FIELD_KEYS = Set.of("starterid", "startername", "title");
    /** {@code start} 命名空间在运行时由系统写入的标准元数据键名（条件表达式引用这些系统字段时放行） */
    private static final Set<String> SYSTEM_START_VARIABLE_KEYS = Set.of("starterId", "starterName", "title");
    /** 合法表单字段标识正则：禁止点号等路径分隔符与空白，避免破坏表达式路径解析 */
    private static final Pattern VALID_FIELD_KEY_PATTERN = Pattern.compile("^[a-zA-Z_][a-zA-Z0-9_-]*$");

    private final WorkflowFormSchemaParser schemaParser;

    /**
     * 构造方法，注入表单 Schema 解析器。
     *
     * @param schemaParser 表单 Schema 解析器
     */
    WorkflowFormPublishValidator(WorkflowFormSchemaParser schemaParser) {
        this.schemaParser = schemaParser;
    }

    /**
     * 节点字段权限解析回调接口。
     */
    @FunctionalInterface
    interface NodePermissionResolver {

        /**
         * 计算指定节点的字段权限映射。
         *
         * @param graph       流程 DAG 图
         * @param nodeId      目标节点 ID
         * @param fields      表单字段定义列表
         * @param defaultPerm 默认权限
         * @return 字段标识到权限的映射
         */
        Map<String, FieldPermission> resolve(
                WorkflowGraph graph,
                String nodeId,
                List<FormFieldDef> fields,
                FieldPermission defaultPerm
        );
    }

    /**
     * 发布前校验：检查配置了超时自动通过（{@code AUTO_APPROVE}）的审批节点是否存在发起阶段未强制填写的审批必填字段，
     * 防止到期后自动通过因必填校验失败而与硬截止策略互相阻塞。
     *
     * @param graph              待发布的流程 DAG 图
     * @param formSchemaJson     待发布的表单 Schema JSON
     * @param permissionResolver 节点字段权限解析器
     */
    void validateAutoApproveRequiredFields(
            WorkflowGraph graph,
            String formSchemaJson,
            NodePermissionResolver permissionResolver
    ) {
        if (graph == null || graph.nodes() == null || graph.nodes().isEmpty()) {
            return;
        }
        List<FormFieldDef> fields = schemaParser.extractFieldDefs(formSchemaJson);
        if (fields.isEmpty()) {
            return;
        }
        WorkflowGraph.WorkflowNode startNode = graph.findStartNode();
        String startNodeId = startNode != null ? startNode.id() : null;
        Map<String, FieldPermission> startPerms =
                permissionResolver.resolve(graph, startNodeId, fields, FieldPermission.EDIT);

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
                    permissionResolver.resolve(graph, node.id(), fields, FieldPermission.READONLY);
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
    void validateFormSchemaForPublish(String formSchemaJson) {
        if (formSchemaJson == null || formSchemaJson.isBlank()) {
            return;
        }
        try {
            JsonNode root = schemaParser.readTreeWithBigDecimal(formSchemaJson);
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
     * 发布前联查条件分支引用的表单字段：仅对可明确解析的 {@code start.<field>} 与 {@code form.<field>} 引用
     * 核对字段是否存在，保留无表单纯编排流程、系统元数据字段（{@code start.starterId}/{@code start.starterName}/{@code start.title}）、
     * 动态节点输出路径以及历史兼容路径。
     *
     * @param graph          待发布的流程 DAG 图
     * @param formSchemaJson 待发布的表单 Schema JSON
     */
    void validateConditionFieldReferencesForPublish(WorkflowGraph graph, String formSchemaJson) {
        if (graph == null || graph.nodes() == null || graph.nodes().isEmpty()) {
            return;
        }
        List<FormFieldDef> fields = schemaParser.extractFieldDefs(formSchemaJson);
        // 未配置表单（null / 空白 / 旧版空数组 "[]"）时发起阶段会透传全部外部参数，跳过表单字段存在性联查
        if (fields.isEmpty() && !schemaParser.isExplicitEmptyV2Schema(formSchemaJson)) {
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
     * 发布前校验：检查表单中所有静态选项控件（SELECT / RADIO / CHECKBOX）均至少配置了一个有效选项，
     * 防止空选项列表被发布后导致表单无法合法选择或绕过选项校验。
     *
     * @param formSchemaJson 待发布的表单 Schema JSON
     */
    void validateStaticOptionDefinitionsForPublish(String formSchemaJson) {
        List<FormFieldDef> fields = schemaParser.extractFieldDefs(formSchemaJson);
        for (FormFieldDef def : fields) {
            if (WorkflowFormSchemaParser.isStaticOptionWidget(def.widget()) && def.options().isEmpty()) {
                // 表单字段【{0}】至少需要配置一个有效选项，请补充后再发布
                throw BusinessException.of(WorkflowErrorCode.DEFINITION_FORM_STATIC_OPTIONS_REQUIRED, def.label());
            }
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
            String widget = WorkflowFormSchemaParser.text(item, "widget", "").toUpperCase(Locale.ROOT);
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
        String legacyType = WorkflowFormSchemaParser.text(item, "type", "text").toLowerCase(Locale.ROOT);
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
        String rawField = WorkflowFormSchemaParser.rawText(item, "field");
        String label = WorkflowFormSchemaParser.text(item, "label", "");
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
        if (WorkflowFormSchemaParser.isStaticOptionWidget(widget)) {
            validateRawStaticOptions(item.get("options"), displayLabel);
        }
    }

    /**
     * 按运行时使用的上下限与正则语法检查发布配置，避免实例发起后才发现规则不可用。
     *
     * @param item   包含校验规则和精度设置的字段
     * @param widget 控件类型
     * @param label  字段展示名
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
        BigDecimal min = WorkflowFormSchemaParser.nullableBigDecimal(rules.get(number ? "min" : "minLength"));
        BigDecimal max = WorkflowFormSchemaParser.nullableBigDecimal(rules.get(number ? "max" : "maxLength"));
        if (min != null && max != null && min.compareTo(max) > 0) {
            // 表单字段的下限不能超过上限
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_FORM_RANGE_INVALID, label);
        }
        if (number && min != null && max != null) {
            Integer precision = WorkflowFormSchemaParser.nullableInt(item.path("props").get("precision"));
            // 将下限向正无穷方向取到允许的精度，得到区间内最小的候选值，负数同样适用。
            if (precision != null && precision >= 0 && min.scale() > precision
                    && min.setScale(precision, RoundingMode.CEILING).compareTo(max) > 0) {
                // 表单字段的取值范围内没有符合小数精度的数值
                throw BusinessException.of(WorkflowErrorCode.DEFINITION_FORM_RANGE_PRECISION_CONFLICT, label);
            }
        }
        String pattern = WorkflowFormSchemaParser.text(rules, "pattern", "");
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
                rawVal = WorkflowFormSchemaParser.rawText(opt, "value");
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
        BigDecimal parsed = WorkflowFormSchemaParser.parseBigDecimalSafe(String.valueOf(rawTimeoutHours));
        return parsed != null && parsed.compareTo(BigDecimal.ZERO) > 0;
    }
}
