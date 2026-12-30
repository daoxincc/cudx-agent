package com.cudx.cloud.retrieval.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.JsonSupport;
import com.cudx.cloud.retrieval.entity.KnowledgeBaseEntity;
import com.cudx.cloud.retrieval.entity.RagEvalDatasetEntity;
import com.cudx.cloud.retrieval.entity.RagEvalQueryEntity;
import com.cudx.cloud.retrieval.entity.RagEvalResultEntity;
import com.cudx.cloud.retrieval.entity.RagEvalRunEntity;
import com.cudx.cloud.retrieval.enums.EvalErrorType;
import com.cudx.cloud.retrieval.enums.RetrievalErrorCode;
import com.cudx.cloud.retrieval.mapper.KnowledgeBaseMapper;
import com.cudx.cloud.retrieval.mapper.RagEvalDatasetMapper;
import com.cudx.cloud.retrieval.mapper.RagEvalQueryMapper;
import com.cudx.cloud.retrieval.mapper.RagEvalResultMapper;
import com.cudx.cloud.retrieval.mapper.RagEvalRunMapper;
import com.cudx.cloud.retrieval.model.CandidateTrace;
import com.cudx.cloud.retrieval.model.GoldDocTrace;
import com.cudx.cloud.retrieval.model.KbRetrievalConfig;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * RAG 评测服务的实体校验、名称批量加载、计数刷新、视图组装与 JSON/字符串辅助协作者。
 */
@Slf4j
final class RagEvalViewAndLookupSupport {

    private final RagEvalDatasetMapper datasetMapper;
    private final RagEvalQueryMapper queryMapper;
    private final RagEvalRunMapper runMapper;
    private final RagEvalResultMapper resultMapper;
    private final KnowledgeBaseMapper kbMapper;
    private final ObjectMapper objectMapper;

    /**
     * 构造 RAG 评测视图组装与查询校验协作者。
     *
     * @param datasetMapper 评测集持久化接口
     * @param queryMapper   评测问句持久化接口
     * @param runMapper     评测实验持久化接口
     * @param resultMapper  评测明细持久化接口
     * @param kbMapper      知识库持久化接口
     * @param objectMapper  JSON 序列化器
     */
    RagEvalViewAndLookupSupport(RagEvalDatasetMapper datasetMapper,
                                RagEvalQueryMapper queryMapper,
                                RagEvalRunMapper runMapper,
                                RagEvalResultMapper resultMapper,
                                KnowledgeBaseMapper kbMapper,
                                ObjectMapper objectMapper) {
        this.datasetMapper = datasetMapper;
        this.queryMapper = queryMapper;
        this.runMapper = runMapper;
        this.resultMapper = resultMapper;
        this.kbMapper = kbMapper;
        this.objectMapper = objectMapper;
    }

    /**
     * 刷新评测集的 Query 总数与域外题计数。
     *
     * @param tenantId  租户 ID
     * @param datasetId 评测集 ID
     * @return 长度为 2 的数组，依次为总问句数与域外题数
     */
    int[] refreshDatasetCounts(String tenantId, UUID datasetId) {
        long total = queryMapper.selectCount(new LambdaQueryWrapper<RagEvalQueryEntity>()
                .eq(RagEvalQueryEntity::getTenantId, tenantId)
                .eq(RagEvalQueryEntity::getDatasetId, datasetId));
        long ood = queryMapper.selectCount(new LambdaQueryWrapper<RagEvalQueryEntity>()
                .eq(RagEvalQueryEntity::getTenantId, tenantId)
                .eq(RagEvalQueryEntity::getDatasetId, datasetId)
                .eq(RagEvalQueryEntity::getOod, true));
        datasetMapper.update(new LambdaUpdateWrapper<RagEvalDatasetEntity>()
                .eq(RagEvalDatasetEntity::getId, datasetId)
                .eq(RagEvalDatasetEntity::getTenantId, tenantId)
                .set(RagEvalDatasetEntity::getQueryCount, (int) total)
                .set(RagEvalDatasetEntity::getOodCount, (int) ood)
                .set(RagEvalDatasetEntity::getUpdatedAt, OffsetDateTime.now()));
        return new int[]{(int) total, (int) ood};
    }

    /**
     * 获取当前认证用户上下文，缺失租户信息时抛出业务异常。
     *
     * @return 当前用户上下文
     */
    UserContext requireUser() {
        UserContext user = UserContextHolder.get();
        if (user == null || !hasText(user.tenantId())) {
            // 未获取到当前认证用户上下文
            throw BusinessException.of(RetrievalErrorCode.EVAL_USER_CONTEXT_MISSING);
        }
        return user;
    }

    /**
     * 校验目标知识库存在且当前用户具备数据范围访问权限。
     *
     * @param tenantId 租户 ID
     * @param kbId     知识库 ID
     * @return 知识库实体
     */
    KnowledgeBaseEntity requireKb(String tenantId, UUID kbId) {
        KnowledgeBaseEntity kb = kbMapper.selectOne(new LambdaQueryWrapper<KnowledgeBaseEntity>()
                .eq(KnowledgeBaseEntity::getId, kbId)
                .eq(KnowledgeBaseEntity::getTenantId, tenantId));
        if (kb == null) {
            // 目标知识库不存在或无访问权限
            throw BusinessException.of(RetrievalErrorCode.EVAL_KB_NOT_FOUND);
        }
        DataScopeValidator.assertCanAccess(kb.getOrgId(), kb.getUserId());
        return kb;
    }

    /**
     * 校验目标评测集存在且当前用户具备数据范围访问权限。
     *
     * @param tenantId  租户 ID
     * @param datasetId 评测集 ID
     * @return 评测集实体
     */
    RagEvalDatasetEntity requireDataset(String tenantId, UUID datasetId) {
        RagEvalDatasetEntity ds = datasetMapper.selectOne(new LambdaQueryWrapper<RagEvalDatasetEntity>()
                .eq(RagEvalDatasetEntity::getId, datasetId)
                .eq(RagEvalDatasetEntity::getTenantId, tenantId));
        if (ds == null) {
            // 评测集不存在或无访问权限
            throw BusinessException.of(RetrievalErrorCode.EVAL_DATASET_NOT_FOUND);
        }
        DataScopeValidator.assertCanAccess(ds.getOrgId(), ds.getUserId());
        return ds;
    }

    /**
     * 校验目标评测实验存在且当前用户具备数据范围访问权限。
     *
     * @param tenantId 租户 ID
     * @param runId    评测实验 ID
     * @return 评测实验实体
     */
    RagEvalRunEntity requireRun(String tenantId, UUID runId) {
        RagEvalRunEntity run = runMapper.selectOne(new LambdaQueryWrapper<RagEvalRunEntity>()
                .eq(RagEvalRunEntity::getId, runId)
                .eq(RagEvalRunEntity::getTenantId, tenantId));
        if (run == null) {
            // 评测实验不存在或无访问权限
            throw BusinessException.of(RetrievalErrorCode.EVAL_RUN_NOT_FOUND);
        }
        DataScopeValidator.assertCanAccess(run.getOrgId(), run.getUserId());
        return run;
    }

    /**
     * 校验目标评测明细存在且其所属评测实验在当前用户数据范围权限内。
     *
     * @param tenantId 租户 ID
     * @param resultId 评测明细 ID
     * @return 评测明细实体
     */
    RagEvalResultEntity requireResult(String tenantId, UUID resultId) {
        RagEvalResultEntity result = resultMapper.selectOne(new LambdaQueryWrapper<RagEvalResultEntity>()
                .eq(RagEvalResultEntity::getId, resultId)
                .eq(RagEvalResultEntity::getTenantId, tenantId));
        if (result == null) {
            // 评测明细不存在或无访问权限
            throw BusinessException.of(RetrievalErrorCode.EVAL_RESULT_NOT_FOUND);
        }
        if (result.getRunId() != null) {
            requireRun(tenantId, result.getRunId());
        }
        return result;
    }

    /**
     * 批量加载知识库 ID 到名称的映射，用于列表视图组装。
     *
     * @param tenantId 租户 ID
     * @param kbIds    知识库 ID 列表
     * @return 知识库 ID 与名称映射
     */
    Map<UUID, String> loadKbNames(String tenantId, List<UUID> kbIds) {
        List<UUID> unique = kbIds.stream().filter(id -> id != null).distinct().toList();
        if (unique.isEmpty()) {
            return Map.of();
        }
        List<KnowledgeBaseEntity> kbs = kbMapper.selectList(new LambdaQueryWrapper<KnowledgeBaseEntity>()
                .select(KnowledgeBaseEntity::getId, KnowledgeBaseEntity::getName)
                .eq(KnowledgeBaseEntity::getTenantId, tenantId)
                .in(KnowledgeBaseEntity::getId, unique));
        Map<UUID, String> map = new HashMap<>(kbs.size() * 2);
        for (KnowledgeBaseEntity kb : kbs) {
            map.put(kb.getId(), kb.getName());
        }
        return map;
    }

    /**
     * 批量加载评测集 ID 到名称的映射，用于实验列表视图组装。
     *
     * @param tenantId 租户 ID
     * @param dsIds    评测集 ID 列表
     * @return 评测集 ID 与名称映射
     */
    Map<UUID, String> loadDatasetNames(String tenantId, List<UUID> dsIds) {
        List<UUID> unique = dsIds.stream().filter(id -> id != null).distinct().toList();
        if (unique.isEmpty()) {
            return Map.of();
        }
        List<RagEvalDatasetEntity> list = datasetMapper.selectList(new LambdaQueryWrapper<RagEvalDatasetEntity>()
                .select(RagEvalDatasetEntity::getId, RagEvalDatasetEntity::getName)
                .eq(RagEvalDatasetEntity::getTenantId, tenantId)
                .in(RagEvalDatasetEntity::getId, unique));
        Map<UUID, String> map = new HashMap<>(list.size() * 2);
        for (RagEvalDatasetEntity ds : list) {
            map.put(ds.getId(), ds.getName());
        }
        return map;
    }

    /**
     * 将评测集实体转换为前端展示视图 Map。
     *
     * @param d      评测集实体
     * @param kbName 关联知识库名称
     * @return 评测集视图 Map
     */
    Map<String, Object> toDatasetView(RagEvalDatasetEntity d, String kbName) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", d.getId());
        m.put("kbId", d.getKbId());
        m.put("kbName", kbName != null ? kbName : "");
        m.put("name", d.getName());
        m.put("description", d.getDescription());
        m.put("queryCount", d.getQueryCount());
        m.put("oodCount", d.getOodCount());
        m.put("createdAt", d.getCreatedAt());
        m.put("updatedAt", d.getUpdatedAt());
        return m;
    }

    /**
     * 将评测问句实体转换为前端展示视图 Map。
     *
     * @param q 评测问句实体
     * @return 评测问句视图 Map
     */
    Map<String, Object> toQueryView(RagEvalQueryEntity q) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", q.getId());
        m.put("datasetId", q.getDatasetId());
        m.put("queryText", q.getQueryText());
        m.put("ood", Boolean.TRUE.equals(q.getOod()));
        m.put("goldDocIds", parseStringList(q.getGoldDocIds()));
        m.put("goldDocNames", parseStringList(q.getGoldDocNames()));
        m.put("goldChunkIds", parseStringList(q.getGoldChunkIds()));
        m.put("tags", parseStringList(q.getTags()));
        m.put("remark", q.getRemark());
        m.put("createdAt", q.getCreatedAt());
        return m;
    }

    /**
     * 将评测实验实体转换为前端展示视图 Map。
     *
     * @param r           评测实验实体
     * @param datasetName 关联评测集名称
     * @param kbName      关联知识库名称
     * @return 评测实验视图 Map
     */
    Map<String, Object> toRunView(RagEvalRunEntity r, String datasetName, String kbName) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.getId());
        m.put("datasetId", r.getDatasetId());
        m.put("datasetName", datasetName != null ? datasetName : "");
        m.put("kbId", r.getKbId());
        m.put("kbName", kbName != null ? kbName : "");
        m.put("runName", r.getRunName());
        m.put("status", r.getStatus());
        m.put("totalCount", r.getTotalCount());
        m.put("completedCount", r.getCompletedCount());
        m.put("traceTopN", r.getTraceTopN());
        m.put("configSnapshot", parseJsonMap(r.getConfigSnapshot()));
        m.put("summaryMetrics", parseJsonMap(r.getSummaryMetrics()));
        m.put("errorMessage", r.getErrorMessage());
        m.put("startedAt", r.getStartedAt());
        m.put("finishedAt", r.getFinishedAt());
        m.put("createdAt", r.getCreatedAt());
        return m;
    }

    /**
     * 将评测明细实体转换为列表摘要视图 Map（不含大体积候选追踪详情）。
     *
     * @param r 评测明细实体
     * @return 评测明细摘要视图 Map
     */
    Map<String, Object> toResultSummaryView(RagEvalResultEntity r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.getId());
        m.put("runId", r.getRunId());
        m.put("queryId", r.getQueryId());
        m.put("queryText", r.getQueryText());
        m.put("ood", Boolean.TRUE.equals(r.getOod()));
        m.put("goldDocIds", parseStringList(r.getGoldDocIds()));
        m.put("goldDocNames", parseStringList(r.getGoldDocNames()));
        m.put("hitAt1", r.getHitAt1());
        m.put("hitAt5", r.getHitAt5());
        m.put("recallAt10", r.getRecallAt10());
        m.put("mrrAt10", r.getMrrAt10());
        m.put("ndcgAt10", r.getNdcgAt10());
        m.put("oodRejected", r.getOodRejected());
        m.put("latencyMs", r.getLatencyMs());
        m.put("autoErrorType", r.getAutoErrorType());
        m.put("humanErrorType", r.getHumanErrorType());
        m.put("effectiveErrorType", hasText(r.getHumanErrorType()) ? r.getHumanErrorType() : r.getAutoErrorType());
        m.put("humanNote", r.getHumanNote());
        m.put("reviewed", Boolean.TRUE.equals(r.getReviewed()));
        m.put("updatedAt", r.getUpdatedAt());
        return m;
    }

    /**
     * 将评测明细实体转换为完整详情视图 Map（含路由指标、标准答案追踪与 Top-N 候选追踪）。
     *
     * @param r 评测明细实体
     * @return 评测明细详情视图 Map
     */
    Map<String, Object> toResultDetailView(RagEvalResultEntity r) {
        Map<String, Object> m = toResultSummaryView(r);
        m.put("routeMetrics", parseJsonMap(r.getRouteMetrics()));
        m.put("goldTrace", parseGoldTraces(r.getGoldTrace()));
        m.put("topCandidates", parseCandidateTraces(r.getTopCandidates()));
        return m;
    }

    /**
     * 校验并规范化人工归因错误类型编码。
     *
     * @param raw 原始错因编码
     * @return 规范化后的 {@link EvalErrorType} 名称
     */
    String validateErrorType(String raw) {
        try {
            return EvalErrorType.valueOf(raw.trim().toUpperCase()).name();
        } catch (IllegalArgumentException ex) {
            // 不支持的归因类型：{0}
            throw BusinessException.of(RetrievalErrorCode.EVAL_ERROR_TYPE_UNSUPPORTED, raw);
        }
    }

    /**
     * 将 JSON 字符串反序列化为知识库检索配置对象（解析失败时回退默认配置）。
     *
     * @param json 检索配置 JSON
     * @return 检索配置对象
     */
    KbRetrievalConfig parseRetrievalConfig(String json) {
        return JsonSupport.readObject(objectMapper, json, KbRetrievalConfig.class, KbRetrievalConfig.defaults());
    }

    /**
     * 将 JSON 数组反序列化为字符串列表。
     *
     * @param json JSON 字符串
     * @return 字符串列表
     */
    List<String> parseStringList(String json) {
        return JsonSupport.readStringList(objectMapper, json);
    }

    /**
     * 将 JSON 对象字符串反序列化为键值 Map。
     *
     * @param json JSON 字符串
     * @return 键值 Map
     */
    Map<String, Object> parseJsonMap(String json) {
        return JsonSupport.readMap(objectMapper, json);
    }

    /**
     * 将 JSON 字符串反序列化为候选追踪列表。
     *
     * @param json 候选追踪 JSON
     * @return 候选追踪列表
     */
    List<CandidateTrace> parseCandidateTraces(String json) {
        return JsonSupport.readList(objectMapper, json, new TypeReference<>() {
        });
    }

    /**
     * 将 JSON 字符串反序列化为标准答案追踪列表。
     *
     * @param json 标准答案追踪 JSON
     * @return 标准答案追踪列表
     */
    List<GoldDocTrace> parseGoldTraces(String json) {
        return JsonSupport.readList(objectMapper, json, new TypeReference<>() {
        });
    }

    /**
     * 将对象安全序列化为 JSON 字符串。
     *
     * @param obj 待序列化对象
     * @return JSON 字符串
     */
    String toJson(Object obj) {
        return JsonSupport.toJson(objectMapper, obj);
    }

    /**
     * 清洗字符串列表，过滤空白项并去除首尾空格。
     *
     * @param raw 原始字符串列表
     * @return 清洗后的字符串列表
     */
    List<String> cleanList(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<String> cleaned = new ArrayList<>();
        for (String s : raw) {
            if (hasText(s)) {
                cleaned.add(s.trim());
            }
        }
        return cleaned;
    }

    /**
     * 判断字符串是否非空且包含非空白字符。
     *
     * @param s 待检查字符串
     * @return 是否有有效文本
     */
    boolean hasText(String s) {
        return s != null && !s.isBlank();
    }

    /**
     * 尝试将字符串解析为 UUID，格式非法或为空时返回 {@code null}。
     *
     * @param raw 原始 UUID 字符串
     * @return 解析后的 UUID 或 {@code null}
     */
    UUID parseUuidOrNull(String raw) {
        if (!hasText(raw)) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            log.debug("忽略非 UUID 格式组织标识: {}", raw);
            return null;
        }
    }

    /**
     * 按最大长度安全截断字符串，入参为空时返回空串。
     *
     * @param s      原始字符串
     * @param maxLen 最大保留字符数
     * @return 截断后的字符串
     */
    String truncate(String s, int maxLen) {
        if (s == null) {
            return "";
        }
        return s.length() > maxLen ? s.substring(0, maxLen) : s;
    }
}
