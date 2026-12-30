package com.cudx.cloud.workflow.controlledaction;

import com.cudx.cloud.api.integration.dto.IntegrationInvokeResponse;
import com.cudx.cloud.api.workflow.enums.ControlledActionStatus;
import com.cudx.cloud.api.workflow.enums.WorkflowInstanceStatus;
import com.cudx.cloud.common.security.UserContext;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 受控外部动作响应解析与通用状态辅助协作者（无状态）。
 * <p>
 * 负责外部响应业务状态提取、终态生效/拒绝判定、回执号提取、状态枚举容错解析以及 JSON/字符串安全转换。
 */
final class ControlledActionExternalResponseSupport {

    private final ObjectMapper objectMapper;

    /**
     * 外部同步写调用响应的分类结果类型。
     */
    enum SyncInvokeOutcomeType {
        /** 外部明确确认生效 */
        CONFIRMED,
        /** 外部已受理或未明确声明业务终态，需转 ACCEPTED 等待核对 */
        ACCEPTED,
        /** 外部明确业务拒绝 */
        REJECTED,
        /** 5xx 或超时断连，保持 EXECUTING 等待外部核对 */
        KEEP_EXECUTING
    }

    /**
     * 外部同步写调用响应的分类结果。
     *
     * @param type      分类类型
     * @param receiptId 外部回执号（仅 CONFIRMED 时有效）
     * @param message   外部结果中文说明
     */
    record SyncInvokeOutcome(SyncInvokeOutcomeType type, String receiptId, String message) {}

    /**
     * 构造受控外部动作响应解析辅助协作者。
     *
     * @param objectMapper JSON 序列化与反序列化器
     */
    ControlledActionExternalResponseSupport(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * 对外部集成中心同步写请求的响应进行分类判定（生效 / 受理 / 拒绝 / 保持执行中）。
     *
     * @param resp 外部集成调用响应
     * @return 分类结果
     */
    SyncInvokeOutcome classifySyncInvokeResponse(IntegrationInvokeResponse resp) {
        if (resp.success() && resp.statusCode() >= 200 && resp.statusCode() < 300) {
            Map<String, Object> extracted = resp.extractedData() != null ? resp.extractedData() : Map.of();
            String receiptId = extractReceiptId(extracted, resp.rawBody());
            String bizStatus = extractBusinessStatus(extracted, resp.rawBody());
            if (isTerminalRejectedStatus(bizStatus)) {
                return new SyncInvokeOutcome(SyncInvokeOutcomeType.REJECTED, "",
                        "外部系统返回明确业务拒绝状态[" + bizStatus + "]");
            }
            if (resp.statusCode() == 202 || !isTerminalEffectiveStatus(bizStatus) || receiptId.isBlank()) {
                // 普通 2xx 未携带明确业务终态（或返回 ACCEPTED/PENDING/PROCESSING）时，严禁误判生效，一律转 ACCEPTED 等待外部查证或回调
                String msg = bizStatus.isBlank()
                        ? "外部系统返回 HTTP " + resp.statusCode() + " 但未声明业务终态，转 ACCEPTED 等待核对"
                        : "外部系统已受理（状态=" + bizStatus + "），等待最终结果确认";
                return new SyncInvokeOutcome(SyncInvokeOutcomeType.ACCEPTED, "", msg);
            }
            return new SyncInvokeOutcome(SyncInvokeOutcomeType.CONFIRMED, receiptId, "外部系统同步确认生效");
        }
        if (resp.statusCode() == 409 || resp.statusCode() == 422 || resp.statusCode() == 400) {
            // 明确业务拒绝或远端 expectedVersion CAS 冲突
            String msg = resp.errorMessage() != null && !resp.errorMessage().isBlank()
                    ? resp.errorMessage()
                    : "外部系统明确拒绝（HTTP " + resp.statusCode() + "）";
            return new SyncInvokeOutcome(SyncInvokeOutcomeType.REJECTED, "", msg);
        }
        // 5xx / 0（超时断连）：严禁判失败或重发，保留已提交的 EXECUTING 待租约过期后核对外部真实结果
        return new SyncInvokeOutcome(SyncInvokeOutcomeType.KEEP_EXECUTING, "", "");
    }

    /**
     * 判断流程实例是否已进入不可再执行外部动作的关闭终态。
     *
     * @param status 流程实例状态
     * @return 已关闭返回 {@code true}
     */
    boolean isInstanceClosedForExecution(String status) {
        return WorkflowInstanceStatus.CANCELLED.name().equals(status)
                || WorkflowInstanceStatus.REJECTED.name().equals(status)
                || WorkflowInstanceStatus.FAILED.name().equals(status)
                || WorkflowInstanceStatus.COMPLETED.name().equals(status);
    }

    /**
     * 安全解析受控动作状态枚举，解析失败时回退为 PENDING_APPROVAL。
     *
     * @param raw 原始状态字符串
     * @return 受控动作状态枚举
     */
    ControlledActionStatus parseStatus(String raw) {
        try {
            return ControlledActionStatus.valueOf(raw);
        } catch (Exception ex) {
            return ControlledActionStatus.PENDING_APPROVAL;
        }
    }

    /**
     * 从外部调用响应的提取字段或原始响应体中提取大写业务状态码。
     *
     * @param extracted 已提取字段映射
     * @param rawBody   原始响应体 JSON
     * @return 大写业务状态字符串（未找到返回空字符串）
     */
    String extractBusinessStatus(Map<String, Object> extracted, String rawBody) {
        for (String key : List.of("status", "actionStatus", "resultStatus", "state")) {
            Object val = extracted.get(key);
            if (val != null && !String.valueOf(val).isBlank()) {
                return String.valueOf(val).trim().toUpperCase(Locale.ROOT);
            }
        }
        if (rawBody != null && !rawBody.isBlank()) {
            Map<String, Object> bodyMap = parseJsonMap(rawBody);
            for (String key : List.of("status", "actionStatus", "resultStatus", "state")) {
                Object val = bodyMap.get(key);
                if (val != null && !String.valueOf(val).isBlank()) {
                    return String.valueOf(val).trim().toUpperCase(Locale.ROOT);
                }
            }
        }
        return "";
    }

    /**
     * 判断当前操作人是否具备指定对账人的裁决权限（管理员、匹配操作人标识或当前登录用户 ID）。
     *
     * @param assigned    动作指定的对账人标识
     * @param operator    当前提交裁决的操作人标识
     * @param currentUser 当前线程用户上下文
     * @return 有权裁决返回 {@code true}
     */
    boolean hasReconcilePermission(String assigned, String operator, UserContext currentUser) {
        boolean isAdmin = currentUser != null && currentUser.admin();
        boolean matchesOperator = operator != null && assigned.equals(operator.trim());
        boolean matchesUserId = currentUser != null && currentUser.userId() != null
                && assigned.equals(currentUser.userId().trim());
        return isAdmin || matchesOperator || matchesUserId;
    }

    /**
     * 解析人工对账裁决结论对应的目标终态；不支持的结论返回 {@code null}。
     *
     * @param decision 大写裁决结论字符串
     * @return 目标终态（RECONCILED_CONFIRMED 或 RECONCILED_FAILED），无法识别返回 {@code null}
     */
    ControlledActionStatus parseReconcileTargetStatus(String decision) {
        if ("CONFIRMED_EFFECTIVE".equals(decision)
                || ControlledActionStatus.RECONCILED_CONFIRMED.name().equals(decision)
                || ControlledActionStatus.CONFIRMED.name().equals(decision)) {
            return ControlledActionStatus.RECONCILED_CONFIRMED;
        }
        if ("CONFIRMED_REJECTED".equals(decision)
                || ControlledActionStatus.RECONCILED_FAILED.name().equals(decision)
                || ControlledActionStatus.REJECTED.name().equals(decision)) {
            return ControlledActionStatus.RECONCILED_FAILED;
        }
        return null;
    }

    /**
     * 判断外部返回的业务状态是否为明确生效终态。
     *
     * @param status 大写业务状态
     * @return 为生效终态返回 {@code true}
     */
    boolean isTerminalEffectiveStatus(String status) {
        return "CONFIRMED".equals(status)
                || "CONFIRMED_EFFECTIVE".equals(status)
                || "EFFECTIVE".equals(status)
                || "SUCCEEDED".equals(status)
                || "SUCCESS".equals(status);
    }

    /**
     * 判断外部返回的业务状态是否为明确拒绝终态。
     *
     * @param status 大写业务状态
     * @return 为拒绝终态返回 {@code true}
     */
    boolean isTerminalRejectedStatus(String status) {
        return "REJECTED".equals(status)
                || "CONFIRMED_REJECTED".equals(status)
                || "FINAL_REJECTED".equals(status)
                || "FAILED_FINAL".equals(status);
    }

    /**
     * 从外部调用响应的提取字段或原始响应体中提取外部回执号。
     *
     * @param extracted 已提取字段映射
     * @param rawBody   原始响应体 JSON
     * @return 外部回执号（未找到返回空字符串）
     */
    String extractReceiptId(Map<String, Object> extracted, String rawBody) {
        for (String key : List.of("receiptId", "externalReceiptId", "orderChangeId", "txId", "id")) {
            Object val = extracted.get(key);
            if (val != null && !String.valueOf(val).isBlank()) {
                return String.valueOf(val).trim();
            }
        }
        if (rawBody != null && !rawBody.isBlank()) {
            Map<String, Object> bodyMap = parseJsonMap(rawBody);
            for (String key : List.of("receiptId", "externalReceiptId", "orderChangeId", "txId")) {
                Object val = bodyMap.get(key);
                if (val != null && !String.valueOf(val).isBlank()) {
                    return String.valueOf(val).trim();
                }
            }
        }
        return "";
    }

    /**
     * 将 JSON 字符串安全解析为键值映射，解析失败时返回空映射。
     *
     * @param json JSON 字符串
     * @return 键值映射
     */
    Map<String, Object> parseJsonMap(String json) {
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

    /**
     * 将对象安全序列化为 JSON 字符串，失败时回退为 {@code "{}"}。
     *
     * @param obj 待序列化对象
     * @return JSON 字符串
     */
    String writeJsonSafe(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            return "{}";
        }
    }

    /**
     * 空值安全转换，返回非空字符串。
     *
     * @param s 原始字符串
     * @return 非空字符串
     */
    String safeStr(String s) {
        return s != null ? s : "";
    }
}
