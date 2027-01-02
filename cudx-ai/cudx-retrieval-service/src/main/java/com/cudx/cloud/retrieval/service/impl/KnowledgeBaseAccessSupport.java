package com.cudx.cloud.retrieval.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cudx.cloud.api.admin.client.AgentAppInternalClient;
import com.cudx.cloud.api.admin.enums.AssetType;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.enums.VisibilityScope;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.retrieval.entity.DocumentFileEntity;
import com.cudx.cloud.retrieval.entity.KnowledgeBaseEntity;
import com.cudx.cloud.retrieval.enums.RetrievalErrorCode;
import com.cudx.cloud.retrieval.mapper.DocumentFileMapper;
import com.cudx.cloud.retrieval.mapper.KnowledgeBaseMapper;
import com.cudx.cloud.retrieval.model.KbIngestionConfig;
import com.cudx.cloud.retrieval.model.KbRetrievalConfig;
import com.cudx.cloud.retrieval.service.KnowledgeBaseService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 知识库访问权限校验与配置序列化协作者。
 * <p>
 * 负责当前用户上下文校验、多维知识库/文档读写权限判定、已授权检索范围收敛、
 * 精排模型路由解析以及知识库摄取/检索 JSON 配置的反序列化与序列化。
 */
@Slf4j
final class KnowledgeBaseAccessSupport {

    private final KnowledgeBaseMapper kbMapper;
    private final DocumentFileMapper docMapper;
    private final ObjectProvider<AgentAppInternalClient> agentAppInternalClientProvider;
    private final ObjectMapper objectMapper;

    /**
     * 构造知识库访问权限与配置协作者。
     *
     * @param kbMapper                       知识库 Mapper
     * @param docMapper                      文档文件 Mapper
     * @param agentAppInternalClientProvider 应用资产权限内部客户端提供者
     * @param objectMapper                   JSON 序列化工具
     */
    KnowledgeBaseAccessSupport(KnowledgeBaseMapper kbMapper,
                               DocumentFileMapper docMapper,
                               ObjectProvider<AgentAppInternalClient> agentAppInternalClientProvider,
                               ObjectMapper objectMapper) {
        this.kbMapper = kbMapper;
        this.docMapper = docMapper;
        this.agentAppInternalClientProvider = agentAppInternalClientProvider;
        this.objectMapper = objectMapper;
    }

    /** 知识库访问权限校验目标快照。 */
    record KbAccessTarget(String kbId, UUID orgId, String creatorId, String visibilityScope) {
    }

    /** 已授权检索过滤范围对象。 */
    record AuthorizedSearchScope(List<UUID> kbIds, List<UUID> docIds, UUID sessionId, Map<UUID, UUID> docKbIds) {

        /**
         * 判断当前已授权检索范围是否为空（知识库、文档与会话均无有效过滤目标）。
         *
         * @return 范围为空时返回 {@code true}，否则返回 {@code false}
         */
        boolean isEmpty() {
            return (kbIds == null || kbIds.isEmpty())
                    && (docIds == null || docIds.isEmpty())
                    && sessionId == null;
        }
    }

    /**
     * 获取当前已认证用户上下文，缺失登录态或租户标识时按 Fail-Closed 策略拒绝访问。
     *
     * @return 当前已认证用户上下文
     */
    UserContext requireUser() {
        UserContext ctx = UserContextHolder.get();
        if (ctx == null || !ctx.isAuthenticated() || ctx.tenantId() == null || ctx.tenantId().isBlank()) {
            // 未登录或缺少租户上下文
            throw BusinessException.of(RetrievalErrorCode.USER_CONTEXT_MISSING);
        }
        return ctx;
    }

    /**
     * 查询当前用户可见的知识库统计列表，并将配置 JSON 列解析为结构化对象。
     *
     * @param ctx 当前用户上下文
     * @return 过滤权限并补齐结构化配置后的知识库列表
     */
    List<Map<String, Object>> listAccessibleKnowledgeBases(UserContext ctx) {
        List<Map<String, Object>> all = kbMapper.selectKnowledgeBasesWithStats(ctx.tenantId());
        Map<String, List<String>> kbGrantMap = fetchKbGrantMap(ctx.tenantId());
        List<Map<String, Object>> filtered = all.stream().filter(row -> {
            String kbIdStr = row.get("id") != null ? row.get("id").toString() : null;
            Object rawOrg = row.get("org_id");
            UUID rowOrg = rawOrg instanceof UUID u ? u : (rawOrg != null ? UUID.fromString(rawOrg.toString()) : null);
            String rowUser = row.get("user_id") != null ? row.get("user_id").toString() : null;
            String visibility = row.get("visibility_scope") != null
                    ? row.get("visibility_scope").toString()
                    : VisibilityScope.ORG.name();
            return canAccessKb(ctx, new KbAccessTarget(kbIdStr, rowOrg, rowUser, visibility), kbGrantMap);
        }).toList();
        return filtered.stream().map(this::enrichKbRowConfigs).toList();
    }

    /**
     * 校验目标知识库存在、属于当前租户且满足可见性、角色资产白名单与组织数据权限范围（读权限）。
     *
     * @param kbId 目标知识库 ID
     * @param ctx  当前用户上下文
     * @return 校验通过的知识库实体
     */
    KnowledgeBaseEntity requireAccessibleKb(UUID kbId, UserContext ctx) {
        KnowledgeBaseEntity kb = kbMapper.selectById(kbId);
        if (kb == null || !Objects.equals(ctx.tenantId(), kb.getTenantId())) {
            // 知识库不存在或无权访问
            throw BusinessException.of(RetrievalErrorCode.KB_NOT_FOUND);
        }
        Map<String, List<String>> kbGrantMap = fetchKbGrantMap(ctx.tenantId());
        KbAccessTarget target = new KbAccessTarget(
                kb.getId().toString(), kb.getOrgId(), kb.getUserId(), kb.getVisibilityScope());
        if (!canAccessKb(ctx, target, kbGrantMap)) {
            // 无权访问该知识库
            throw BusinessException.of(RetrievalErrorCode.KB_ACCESS_DENIED);
        }
        return kb;
    }

    /**
     * 校验当前用户对目标知识库具备写/管理权限（先校验可读，再强制落实五级数据权限写边界，防止误删他人共享知识库）。
     *
     * @param kbId 目标知识库 ID
     * @param ctx  当前用户上下文
     * @return 具备管理权限的知识库实体
     */
    KnowledgeBaseEntity requireManageableKb(UUID kbId, UserContext ctx) {
        KnowledgeBaseEntity kb = requireAccessibleKb(kbId, ctx);
        DataScopeValidator.assertCanAccess(ctx, kb.getOrgId(), kb.getUserId());
        return kb;
    }

    /**
     * 综合校验知识库可见性范围（PRIVATE / ORG / TENANT）、角色资产白名单（KB）与五级组织数据权限。
     *
     * @param ctx        当前用户上下文
     * @param target     目标知识库属性快照
     * @param kbGrantMap 租户下 KB 资产角色白名单映射（为 {@code null} 表示查询失败，按 Fail-Closed 处理）
     * @return 有权访问返回 {@code true}
     */
    boolean canAccessKb(UserContext ctx,
                        KbAccessTarget target,
                        Map<String, List<String>> kbGrantMap) {
        if (ctx.admin() || ctx.matchesCreator(target.creatorId())) {
            return true;
        }
        // 1. 角色资产白名单校验（若已为该知识库配置角色白名单则优先强制匹配；拉取失败时 Fail-Closed）
        if (kbGrantMap == null) {
            return false;
        }
        List<String> grantedRoles = target.kbId() != null ? kbGrantMap.get(target.kbId()) : null;
        if (grantedRoles != null && !grantedRoles.isEmpty()) {
            Set<String> userRoles = ctx.roles() != null ? ctx.roles() : Set.of();
            if (grantedRoles.stream().noneMatch(userRoles::contains)) {
                return false;
            }
        }
        // 2. 可见性范围校验：PRIVATE 仅创建人/管理员可见；TENANT 同租户放行；ORG 走五级组织数据权限
        if (VisibilityScope.PRIVATE.matches(target.visibilityScope())) {
            return false;
        }
        if (VisibilityScope.TENANT.matches(target.visibilityScope())) {
            return true;
        }
        return DataScopeValidator.canAccess(ctx, target.orgId(), target.creatorId());
    }

    /**
     * 拉取租户 KB 类型角色资产白名单（未配置客户端时返回空 Map；调用异常时返回 null 触发 Fail-Closed）。
     *
     * @param tenantId 租户标识
     * @return 知识库 ID 到允许角色编码列表的映射，拉取失败时返回 {@code null}
     */
    Map<String, List<String>> fetchKbGrantMap(String tenantId) {
        AgentAppInternalClient client = agentAppInternalClientProvider != null
                ? agentAppInternalClientProvider.getIfAvailable()
                : null;
        if (client == null) {
            return Map.of();
        }
        try {
            R<Map<String, List<String>>> resp = client.listAssetGrantMap(AssetType.KB.name(), tenantId);
            return resp != null && resp.data() != null ? resp.data() : Map.of();
        } catch (Exception ex) {
            log.warn("查询知识库角色资产白名单失败，按 Fail-Closed 策略拒绝非管理员访问: tenantId={}, reason={}",
                    tenantId, ex.getMessage());
            return null;
        }
    }

    /**
     * 校验目标文档存在、属于当前租户且当前用户有权访问其所属知识库或临时会话（读权限）。
     *
     * @param docId 目标文档 ID
     * @param ctx   当前用户上下文
     * @return 校验通过的文档实体
     */
    DocumentFileEntity requireAccessibleDoc(UUID docId, UserContext ctx) {
        DocumentFileEntity doc = docMapper.selectById(docId);
        if (doc == null || !Objects.equals(ctx.tenantId(), doc.getTenantId())) {
            // 文档不存在或无权访问
            throw BusinessException.of(RetrievalErrorCode.DOC_NOT_FOUND);
        }
        if (doc.getKbId() != null) {
            requireAccessibleKb(doc.getKbId(), ctx);
        } else if (!ctx.admin() && !ctx.matchesCreator(doc.getUserId())) {
            // 无权访问其他用户的会话临时附件
            throw BusinessException.of(RetrievalErrorCode.SESSION_ATTACHMENT_ACCESS_DENIED);
        }
        return doc;
    }

    /**
     * 校验目标文档存在、属于当前租户且当前用户有权删除/修改其所属知识库文档或本人临时附件（写权限）。
     *
     * @param docId 目标文档 ID
     * @param ctx   当前用户上下文
     * @return 具备管理权限的文档实体
     */
    DocumentFileEntity requireManageableDoc(UUID docId, UserContext ctx) {
        DocumentFileEntity doc = docMapper.selectById(docId);
        if (doc == null || !Objects.equals(ctx.tenantId(), doc.getTenantId())) {
            // 文档不存在或无权访问
            throw BusinessException.of(RetrievalErrorCode.DOC_NOT_FOUND);
        }
        if (doc.getKbId() != null) {
            requireManageableKb(doc.getKbId(), ctx);
        } else if (!ctx.admin() && !ctx.matchesCreator(doc.getUserId())) {
            // 无权删除其他用户的会话临时附件
            throw BusinessException.of(RetrievalErrorCode.SESSION_ATTACHMENT_DELETE_DENIED);
        }
        return doc;
    }

    /**
     * 计算当前用户在本次检索中真正有权访问的知识库 ID 与文档 ID 集合。
     *
     * @param ctx 当前用户上下文
     * @param req 混合检索查询参数
     * @return 过滤后的已授权检索范围对象
     */
    AuthorizedSearchScope resolveAuthorizedSearchScope(UserContext ctx, KnowledgeBaseService.HybridSearchQuery req) {
        Set<UUID> authorizedKbSet = new HashSet<>();
        for (Map<String, Object> row : listAccessibleKnowledgeBases(ctx)) {
            Object rawId = row.get("id");
            if (rawId instanceof UUID u) {
                authorizedKbSet.add(u);
            } else if (rawId != null) {
                authorizedKbSet.add(UUID.fromString(rawId.toString()));
            }
        }

        List<UUID> reqKbIds = req.kbIds();
        List<UUID> reqDocIds = req.docIds();
        boolean hasReqKb = reqKbIds != null && !reqKbIds.isEmpty();
        boolean hasReqDoc = reqDocIds != null && !reqDocIds.isEmpty();

        List<UUID> effectiveKbIds;
        if (hasReqKb) {
            effectiveKbIds = reqKbIds.stream().filter(authorizedKbSet::contains).distinct().toList();
        } else if (!hasReqDoc && req.sessionId() == null) {
            effectiveKbIds = new ArrayList<>(authorizedKbSet);
        } else {
            effectiveKbIds = List.of();
        }

        List<UUID> effectiveDocIds = List.of();
        Map<UUID, UUID> docKbIds = new HashMap<>();
        if (hasReqDoc) {
            List<DocumentFileEntity> docs = docMapper.selectList(new LambdaQueryWrapper<DocumentFileEntity>()
                    .eq(DocumentFileEntity::getTenantId, ctx.tenantId())
                    .in(DocumentFileEntity::getId, reqDocIds));
            // 仅保留已授权文档的归属，供向量分组使用，不扩大知识库查询范围。
            for (DocumentFileEntity doc : docs) {
                if (doc.getKbId() != null && authorizedKbSet.contains(doc.getKbId())) {
                    docKbIds.put(doc.getId(), doc.getKbId());
                }
            }
            effectiveDocIds = docs.stream()
                    .filter(doc -> docKbIds.containsKey(doc.getId())
                            || (doc.getKbId() == null && (ctx.admin() || Objects.equals(ctx.userId(), doc.getUserId()))))
                    .map(DocumentFileEntity::getId)
                    .distinct()
                    .toList();
        }
        return new AuthorizedSearchScope(effectiveKbIds, effectiveDocIds, req.sessionId(), Map.copyOf(docKbIds));
    }

    /**
     * 批量加载已授权的知识库实体映射，避免 N+1 查询。
     *
     * @param kbIds    已授权知识库 ID 列表
     * @param tenantId 租户标识
     * @return 知识库 ID 到实体的映射
     */
    Map<UUID, KnowledgeBaseEntity> loadAuthorizedKbMap(List<UUID> kbIds, String tenantId) {
        if (kbIds == null || kbIds.isEmpty()) {
            return Map.of();
        }
        List<KnowledgeBaseEntity> list = kbMapper.selectList(new LambdaQueryWrapper<KnowledgeBaseEntity>()
                .eq(KnowledgeBaseEntity::getTenantId, tenantId)
                .in(KnowledgeBaseEntity::getId, kbIds));
        Map<UUID, KnowledgeBaseEntity> map = new HashMap<>(list.size());
        for (KnowledgeBaseEntity kb : list) {
            map.put(kb.getId(), kb);
        }
        return map;
    }

    /**
     * 从参与检索的知识库集合中解析精排模型 ID（单库直接取绑定值，多库取首个非空配置）。
     *
     * @param kbIds 参与检索的知识库 ID 列表
     * @param kbMap 已授权知识库实体映射
     * @return 生效的精排模型 ID，未配置时返回 {@code null}
     */
    UUID resolveRerankModelId(List<UUID> kbIds, Map<UUID, KnowledgeBaseEntity> kbMap) {
        if (kbIds == null || kbMap == null) {
            return null;
        }
        for (UUID kbId : kbIds) {
            KnowledgeBaseEntity kb = kbMap.get(kbId);
            if (kb != null && kb.getRerankModelId() != null) {
                return kb.getRerankModelId();
            }
        }
        return null;
    }

    /**
     * 将知识库列表行中的 JSON 字符串配置列解析为结构化对象以便前端直接消费。
     *
     * @param rawRow 数据库查询返回的知识库原始行映射
     * @return 配置列已反序列化后的知识库行映射
     */
    Map<String, Object> enrichKbRowConfigs(Map<String, Object> rawRow) {
        Map<String, Object> row = new LinkedHashMap<>(rawRow);
        row.put("ingestion_config", parseIngestionConfig(asString(rawRow.get("ingestion_config"))));
        row.put("retrieval_config", parseRetrievalConfig(asString(rawRow.get("retrieval_config"))));
        return row;
    }

    /**
     * 反序列化知识库摄取配置 JSON，异常或空串时回退安全默认值。
     *
     * @param rawJson 原始摄取配置 JSON 字符串
     * @return 解析后的知识库摄取配置对象
     */
    KbIngestionConfig parseIngestionConfig(String rawJson) {
        if (rawJson == null || rawJson.isBlank() || "{}".equals(rawJson.trim())) {
            return KbIngestionConfig.defaults();
        }
        try {
            KbIngestionConfig parsed = objectMapper.readValue(rawJson, KbIngestionConfig.class);
            return parsed != null ? parsed : KbIngestionConfig.defaults();
        } catch (Exception ex) {
            log.warn("解析知识库摄取配置失败，回退默认配置: reason={}", ex.getMessage());
            return KbIngestionConfig.defaults();
        }
    }

    /**
     * 反序列化知识库检索配置 JSON，异常或空串时回退安全默认值。
     *
     * @param rawJson 原始检索配置 JSON 字符串
     * @return 解析后的知识库检索配置对象
     */
    KbRetrievalConfig parseRetrievalConfig(String rawJson) {
        if (rawJson == null || rawJson.isBlank() || "{}".equals(rawJson.trim())) {
            return KbRetrievalConfig.defaults();
        }
        try {
            KbRetrievalConfig parsed = objectMapper.readValue(rawJson, KbRetrievalConfig.class);
            return parsed != null ? parsed : KbRetrievalConfig.defaults();
        } catch (Exception ex) {
            log.warn("解析知识库检索配置失败，回退默认配置: reason={}", ex.getMessage());
            return KbRetrievalConfig.defaults();
        }
    }

    /**
     * 安全序列化配置对象为 JSON 字符串。
     *
     * @param obj 待序列化配置对象
     * @return JSON 字符串，序列化失败时降级返回 {@code "{}"}
     */
    String serializeJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            log.warn("序列化配置对象失败，降级为空 JSON 对象: reason={}", ex.getMessage());
            return "{}";
        }
    }

    /**
     * 安全转换可空对象为字符串。
     *
     * @param val 待转换对象
     * @return 字符串值，入参为 {@code null} 时返回 {@code null}
     */
    private String asString(Object val) {
        return val != null ? String.valueOf(val) : null;
    }
}
