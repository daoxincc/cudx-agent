package com.cudx.cloud.retrieval.model;

import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.retrieval.entity.KnowledgeBaseEntity;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 在线检索管线共享上下文对象（跨召回器、融合器、精排器与后处理器传递，避免方法参数超限）。
 *
 * @param userContext       当前已认证用户上下文（用于多租户与数据权限隔离）
 * @param query             原始检索问句
 * @param effectiveKbIds    已授权的知识库 ID 列表
 * @param effectiveDocIds   已授权的文档 ID 列表
 * @param sessionId         会话临时附件所属会话 ID（可为空）
 * @param docKbIds          已授权文档与所属知识库的映射，临时附件无归属
 * @param authorizedKbMap   已授权知识库实体映射（用于解析异构 Embedding/Rerank 模型与配置）
 * @param retrievalConfig   本次生效的检索参数配置（合并知识库默认配置与单次请求覆盖值）
 * @param topK              最终返回条数上限
 * @param candidateLimit    各单路召回器候选池上限
 * @param enableRerank      本次是否启用精排
 * @param rerankUrlOverride 可选的临时覆盖精排地址
 * @param rerankModelId     解析得到的目标精排模型 ID（可为空）
 */
public record RetrievalContext(
        UserContext userContext,
        String query,
        List<UUID> effectiveKbIds,
        List<UUID> effectiveDocIds,
        UUID sessionId,
        Map<UUID, UUID> docKbIds,
        Map<UUID, KnowledgeBaseEntity> authorizedKbMap,
        KbRetrievalConfig retrievalConfig,
        int topK,
        int candidateLimit,
        boolean enableRerank,
        String rerankUrlOverride,
        UUID rerankModelId
) {}
