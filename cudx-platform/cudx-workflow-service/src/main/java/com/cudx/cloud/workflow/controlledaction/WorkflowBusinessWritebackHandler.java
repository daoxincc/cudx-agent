package com.cudx.cloud.workflow.controlledaction;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.workflow.entity.WfBizDocumentStatusEntity;
import com.cudx.cloud.workflow.entity.WfControlledActionEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfOutboxEventEntity;
import com.cudx.cloud.workflow.mapper.WfBizDocumentStatusMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import com.cudx.cloud.workflow.mapper.typehandler.PgJsonbStringTypeHandler;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 试点受控动作默认本地业务回写处理器（Wave 1 G2）。
 * <p>
 * 在同事务防重账本保护下，同时完成两项原子业务回写：
 * <ol>
 *   <li>将外部确认生效的试点业务单据状态（如订单变更后的 {@code CONFIRMED_EFFECTIVE}、最新版本号、
 *       {@code lastActionId} 与 {@code lastExternalReceiptId}）UPSERT 落盘至
 *       {@code workflow_center.wf_biz_document_status} 业务单据状态表；</li>
 *   <li>同步回写流程实例上下文 {@code variables.businessWriteback} 与业务单号 {@code biz_key}，
 *       供后续通知、归档、对账节点直接消费。</li>
 * </ol>
 */
@Slf4j
@Component
public class WorkflowBusinessWritebackHandler implements ControlledActionWritebackHandler {

    private static final String DEFAULT_BIZ_OBJECT_TYPE = "ORDER";
    private static final String STATUS_CONFIRMED_EFFECTIVE = "CONFIRMED_EFFECTIVE";

    private final WfInstanceMapper instanceMapper;
    private final WfBizDocumentStatusMapper bizDocumentStatusMapper;
    private final ObjectMapper objectMapper;

    /**
     * 兼容双参构造（单测未装配单据状态表时使用）。
     */
    public WorkflowBusinessWritebackHandler(WfInstanceMapper instanceMapper, ObjectMapper objectMapper) {
        this(instanceMapper, null, objectMapper);
    }

    /**
     * 构造本地业务回写处理器。
     *
     * @param instanceMapper          流程实例 Mapper
     * @param bizDocumentStatusMapper 试点业务单据状态表 Mapper
     * @param objectMapper            JSON 序列化器
     */
    @Autowired
    public WorkflowBusinessWritebackHandler(
            WfInstanceMapper instanceMapper,
            @Autowired(required = false) WfBizDocumentStatusMapper bizDocumentStatusMapper,
            ObjectMapper objectMapper
    ) {
        this.instanceMapper = instanceMapper;
        this.bizDocumentStatusMapper = bizDocumentStatusMapper;
        this.objectMapper = objectMapper;
    }

    @Override
    public Map<String, Object> applyBusinessWriteback(WfControlledActionEntity action, WfOutboxEventEntity event) {
        OffsetDateTime now = OffsetDateTime.now();
        String bizObjectId = resolveBizObjectId(action);
        String bizObjectType = resolveBizObjectType(action.getActionCode());
        Map<String, Object> record = buildWritebackRecord(action, now);

        // 1. 同事务原子回写试点业务单据状态表 wf_biz_document_status
        if (bizDocumentStatusMapper != null) {
            WfBizDocumentStatusEntity doc = new WfBizDocumentStatusEntity();
            doc.setId(UuidV7Util.nextId());
            doc.setTenantId(action.getTenantId() != null && !action.getTenantId().isBlank()
                    ? action.getTenantId() : "default");
            doc.setOrgId(action.getOrgId());
            doc.setBizObjectType(bizObjectType);
            doc.setBizObjectId(bizObjectId);
            doc.setBizObjectVersion(safe(action.getBizObjectVersion()));
            doc.setBusinessStatus(STATUS_CONFIRMED_EFFECTIVE);
            doc.setLastInstanceId(action.getInstanceId());
            doc.setLastActionId(action.getId());
            doc.setLastActionCode(safe(action.getActionCode()));
            doc.setLastExternalReceiptId(safe(action.getExternalReceiptId()));
            doc.setPayloadSnapshot(writeJsonSafe(record));
            doc.setCreatedAt(now);
            doc.setUpdatedAt(now);
            bizDocumentStatusMapper.upsertDocumentStatus(doc);
        }

        // 2. 同步回写流程实例业务变量与 biz_key
        if (action.getInstanceId() != null) {
            WfInstanceEntity instance = instanceMapper.selectById(action.getInstanceId());
            if (instance != null) {
                Map<String, Object> vars = parseJsonMap(instance.getVariables());
                applyWritebackToVariables(vars, action, record);

                LambdaUpdateWrapper<WfInstanceEntity> update = new LambdaUpdateWrapper<WfInstanceEntity>()
                        .eq(WfInstanceEntity::getId, instance.getId())
                        .set(WfInstanceEntity::getVariables, writeJsonSafe(vars),
                                "typeHandler=" + PgJsonbStringTypeHandler.class.getName())
                        .set(WfInstanceEntity::getUpdatedAt, now);
                if (instance.getBizKey() == null || instance.getBizKey().isBlank()) {
                    update.set(WfInstanceEntity::getBizKey, bizObjectId);
                }
                instanceMapper.update(update);
            }
        }
        return record;
    }

    /**
     * 解析受控动作对应的业务单据标识（为空时退化为动作主键）。
     *
     * @param action 受控动作记录
     * @return 业务单据标识
     */
    public static String resolveBizObjectId(WfControlledActionEntity action) {
        return action.getBizObjectId() != null && !action.getBizObjectId().isBlank()
                ? action.getBizObjectId().trim()
                : action.getId().toString();
    }

    /**
     * 按统一契约构建受控动作本地业务回写摘要（同时供实时回写与历史截断日志重放复用，杜绝双轨漂移）。
     *
     * @param action      已确认外部生效的受控动作记录
     * @param writebackAt 回写时间（为空时取当前时间）
     * @return 本地业务回写摘要映射
     */
    public static Map<String, Object> buildWritebackRecord(WfControlledActionEntity action, OffsetDateTime writebackAt) {
        OffsetDateTime effectiveTime = writebackAt != null ? writebackAt : OffsetDateTime.now();
        String bizObjectId = resolveBizObjectId(action);
        String bizObjectType = resolveBizObjectType(action.getActionCode());

        Map<String, Object> record = new LinkedHashMap<>();
        record.put("actionId", action.getId().toString());
        record.put("actionCode", safeValue(action.getActionCode()));
        record.put("bizObjectType", bizObjectType);
        record.put("bizObjectId", bizObjectId);
        record.put("bizObjectVersion", safeValue(action.getBizObjectVersion()));
        record.put("externalReceiptId", safeValue(action.getExternalReceiptId()));
        record.put("businessStatus", STATUS_CONFIRMED_EFFECTIVE);
        record.put("writebackAt", effectiveTime.toString());
        return record;
    }

    /**
     * 将业务回写摘要按统一契约并入流程实例变量映射（覆盖更新为最新回执，供实时回写与重放复用）。
     *
     * @param vars   流程实例变量映射
     * @param action 受控动作记录
     * @param record 业务回写摘要
     */
    public static void applyWritebackToVariables(
            Map<String, Object> vars,
            WfControlledActionEntity action,
            Map<String, Object> record
    ) {
        String bizObjectId = resolveBizObjectId(action);
        Map<String, Object> writebacks = extractMapStatic(vars.get("businessWriteback"));
        writebacks.put(bizObjectId, record);
        vars.put("businessWriteback", writebacks);
        vars.put("lastExternalReceiptId", safeValue(action.getExternalReceiptId()));
        vars.put("lastBusinessWritebackStatus", STATUS_CONFIRMED_EFFECTIVE);
    }

    /**
     * 从动作编码前缀推导业务单据类型（支持点号或冒号分隔，缺省返回 ORDER）。
     *
     * @param actionCode 受控动作编码
     * @return 大写业务单据类型
     */
    private static String resolveBizObjectType(String actionCode) {
        if (actionCode == null || actionCode.isBlank()) {
            return DEFAULT_BIZ_OBJECT_TYPE;
        }
        String normalized = actionCode.trim();
        int sep = normalized.indexOf('.');
        if (sep > 0) {
            return normalized.substring(0, sep).toUpperCase();
        }
        int colon = normalized.indexOf(':');
        if (colon > 0) {
            return normalized.substring(0, colon).toUpperCase();
        }
        return DEFAULT_BIZ_OBJECT_TYPE;
    }

    /**
     * 将未知对象安全转换为可变的键值映射副本。
     *
     * @param raw 原始对象
     * @return 键值映射副本（非 Map 时返回空映射）
     */
    private static Map<String, Object> extractMapStatic(Object raw) {
        if (raw instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() != null) {
                    copy.put(String.valueOf(entry.getKey()), entry.getValue());
                }
            }
            return copy;
        }
        return new LinkedHashMap<>();
    }

    /**
     * 空值安全转换，返回非空字符串。
     *
     * @param value 原始字符串
     * @return 非空字符串
     */
    private static String safeValue(String value) {
        return value != null ? value : "";
    }

    /**
     * 将 JSON 字符串安全解析为有序键值映射，失败时返回空映射。
     *
     * @param json JSON 字符串
     * @return 有序键值映射
     */
    private Map<String, Object> parseJsonMap(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {});
            return parsed != null ? parsed : new LinkedHashMap<>();
        } catch (Exception ex) {
            return new LinkedHashMap<>();
        }
    }

    /**
     * 将对象安全序列化为 JSON 字符串，失败时回退为 {@code "{}"}。
     *
     * @param obj 待序列化对象
     * @return JSON 字符串
     */
    private String writeJsonSafe(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            return "{}";
        }
    }

    /**
     * 空值安全转换，返回非空字符串。
     *
     * @param val 原始字符串
     * @return 非空字符串
     */
    private String safe(String val) {
        return val != null ? val : "";
    }
}
