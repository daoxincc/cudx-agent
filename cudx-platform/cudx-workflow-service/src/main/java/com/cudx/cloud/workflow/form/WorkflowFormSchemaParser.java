package com.cudx.cloud.workflow.form;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 工作流自定义表单 Schema 解析器。
 * <p>
 * 负责将 v2 栅格排版树形 Schema 与 v1 平铺字段数组解析为统一的 {@link FormFieldDef} 列表，
 * 并提供 JSON 节点高精度数值与文本提取能力。
 */
@Slf4j
final class WorkflowFormSchemaParser {

    private final ObjectMapper objectMapper;

    /**
     * 构造方法，注入 JSON 序列化器。
     *
     * @param objectMapper Jackson 对象映射器
     */
    WorkflowFormSchemaParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * 以高精度浮点模式读取表单 Schema JSON 树，防止规则边界在解析阶段提前舍入为 double。
     *
     * @param formSchemaJson 表单 Schema JSON
     * @return 解析后的 JSON 根节点
     */
    JsonNode readTreeWithBigDecimal(String formSchemaJson) {
        return objectMapper.reader()
                .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .readTree(formSchemaJson);
    }

    /**
     * 从表单 Schema JSON 中递归提取全部业务字段定义（兼容 v1 数组与 v2 布局树）。
     *
     * @param formSchemaJson 表单 Schema JSON
     * @return 按展示顺序排列的字段定义列表
     */
    List<FormFieldDef> extractFieldDefs(String formSchemaJson) {
        List<FormFieldDef> result = new ArrayList<>();
        if (formSchemaJson == null || formSchemaJson.isBlank()) {
            return result;
        }
        try {
            JsonNode root = readTreeWithBigDecimal(formSchemaJson);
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
     * 判断表单 Schema JSON 是否为明确声明了 V2 结构（包含 {@code items} 数组）但无任何业务字段的空表单。
     *
     * @param formSchemaJson 表单 Schema JSON
     * @return 为明确空 V2 表单返回 {@code true}
     */
    boolean isExplicitEmptyV2Schema(String formSchemaJson) {
        if (formSchemaJson == null || formSchemaJson.isBlank()) {
            return false;
        }
        try {
            JsonNode root = objectMapper.readTree(formSchemaJson);
            return root != null && root.isObject() && root.has("items") && root.get("items").isArray();
        } catch (Exception ex) {
            log.debug("判断空 V2 表单 Schema 时解析失败: {}", ex.getMessage());
            return false;
        }
    }

    /**
     * 判断控件类型是否属于在表单 Schema 内声明静态选项列表的控件（动态字典与人员选择不走静态选项校验）。
     *
     * @param widget 控件类型名称
     * @return 为 SELECT / RADIO / CHECKBOX 返回 {@code true}
     */
    static boolean isStaticOptionWidget(String widget) {
        return "SELECT".equalsIgnoreCase(widget)
                || "RADIO".equalsIgnoreCase(widget)
                || "CHECKBOX".equalsIgnoreCase(widget);
    }

    /**
     * 安全读取 JSON 节点指定文本字段并去除首尾空白，缺失时返回默认值。
     *
     * @param node         父级 JSON 节点
     * @param key          目标属性名
     * @param defaultValue 缺失或为空时的默认值
     * @return 去除首尾空白后的文本值或默认值
     */
    static String text(JsonNode node, String key, String defaultValue) {
        JsonNode child = node.get(key);
        if (child == null || child.isNull()) {
            return defaultValue;
        }
        String str = child.asText();
        return str != null ? str.trim() : defaultValue;
    }

    /**
     * 读取 JSON 节点指定属性的原始文本（保留首尾空白），缺失或为 null 时返回空字符串。
     *
     * @param node 父级 JSON 节点
     * @param key  目标属性名
     * @return 原始文本值
     */
    static String rawText(JsonNode node, String key) {
        JsonNode child = node.get(key);
        if (child == null || child.isNull()) {
            return "";
        }
        String str = child.asText();
        return str != null ? str : "";
    }

    /**
     * 安全读取可空整型 JSON 节点，空白或非法数字返回 {@code null}。
     *
     * @param node 目标 JSON 节点
     * @return 解析得到的整数，为空或非法时返回 null
     */
    static Integer nullableInt(JsonNode node) {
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
    static BigDecimal nullableBigDecimal(JsonNode node) {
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
    static Integer parseIntSafe(String raw) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ex) {
            log.debug("解析表单整数配置失败: raw={}", raw);
            return null;
        }
    }

    /**
     * 安全解析有限十进制数字字符串，拒绝 {@code NaN}、无穷大、超大指数溢出与非法格式。
     *
     * @param raw 原始数字字符串
     * @return 解析得到的有限十进制数值，格式非法或溢出时返回 null
     */
    static BigDecimal parseBigDecimalSafe(String raw) {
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
            log.debug("解析表单数值配置失败: raw={}", trimmed);
            return null;
        }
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
}
