package com.cudx.cloud.retrieval.retriever;

import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.retrieval.client.EmbeddingClient;
import com.cudx.cloud.retrieval.constant.RagConstants;
import com.cudx.cloud.retrieval.entity.KnowledgeBaseEntity;
import com.cudx.cloud.retrieval.enums.RagPipelineStage;
import com.cudx.cloud.retrieval.mapper.DocumentChunkMapper;
import com.cudx.cloud.retrieval.model.RagCapabilityDescriptor;
import com.cudx.cloud.retrieval.model.RetrievalContext;
import com.cudx.cloud.retrieval.model.ScoredChunk;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 语义向量召回器（默认向量通道实现）。
 * <p>
 * 支持**多知识库异构向量模型自动分组并行召回**：
 * 当单次检索跨越多个知识库且绑定了不同的向量模型（或不同维度）时，按 {@code embeddingModelId}
 * 分组分别计算 Query 向量并在同维度子集内召回，避免跨向量空间混算或维度不匹配错误。
 */
@Slf4j
@Component
public class PgVectorRetriever implements Retriever {

    private static final String DEFAULT_MODEL_KEY = "DEFAULT";

    private final EmbeddingClient embeddingClient;
    private final DocumentChunkMapper chunkMapper;
    private final ExecutorService rawGroupExecutor = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("cudx-rag-vec-group-", 0).factory()
    );
    private final ExecutorService groupExecutor = UserContextHolder.wrapExecutor(rawGroupExecutor);

    /**
     * 构造语义向量召回器。
     *
     * @param embeddingClient 文本向量化客户端
     * @param chunkMapper     切片数据访问接口
     */
    public PgVectorRetriever(EmbeddingClient embeddingClient, DocumentChunkMapper chunkMapper) {
        this.embeddingClient = embeddingClient;
        this.chunkMapper = chunkMapper;
    }

    /** 容器销毁时优雅关闭虚拟线程执行器。 */
    @PreDestroy
    public void shutdown() {
        rawGroupExecutor.shutdown();
    }

    @Override
    public String channelCode() {
        return RagConstants.CHANNEL_VECTOR;
    }

    @Override
    public RetrievalChannelResult retrieve(RetrievalContext ctx) {
        long startAll = System.currentTimeMillis();
        UserContext user = ctx.userContext();

        // 按向量模型 ID 对知识库分组；若无知识库过滤（仅按文档或会话附件检索）则归入默认模型组
        Map<String, ModelGroup> groups = buildModelGroups(ctx);
        if (groups.isEmpty()) {
            return new RetrievalChannelResult(channelCode(), List.of(), 0L, Map.of("embedMs", 0L, "vectorMs", 0L));
        }

        List<CompletableFuture<GroupSearchOutcome>> futures = new ArrayList<>(groups.size());
        for (ModelGroup group : groups.values()) {
            futures.add(CompletableFuture.supplyAsync(() -> executeGroupSearch(user, ctx, group), groupExecutor));
        }

        long maxEmbedMs = 0L;
        long maxVectorMs = 0L;
        Map<String, ScoredChunk> mergedByChunkId = new LinkedHashMap<>();
        for (CompletableFuture<GroupSearchOutcome> future : futures) {
            GroupSearchOutcome outcome = future.join();
            maxEmbedMs = Math.max(maxEmbedMs, outcome.embedMs());
            maxVectorMs = Math.max(maxVectorMs, outcome.vectorMs());
            for (ScoredChunk chunk : outcome.chunks()) {
                mergedByChunkId.merge(chunk.getChunkId(), chunk,
                        (existing, incoming) -> incoming.getVectorScore() > existing.getVectorScore() ? incoming : existing);
            }
        }

        List<ScoredChunk> sorted = new ArrayList<>(mergedByChunkId.values());
        sorted.sort(Comparator.comparingDouble(ScoredChunk::getVectorScore).reversed());
        if (sorted.size() > ctx.candidateLimit()) {
            sorted = new ArrayList<>(sorted.subList(0, ctx.candidateLimit()));
        }
        long totalMs = System.currentTimeMillis() - startAll;
        return new RetrievalChannelResult(
                channelCode(),
                sorted,
                totalMs,
                Map.of("embedMs", maxEmbedMs, "vectorMs", maxVectorMs, "modelGroups", groups.size())
        );
    }

    @Override
    public RagCapabilityDescriptor describe() {
        return new RagCapabilityDescriptor(
                RagPipelineStage.RETRIEVER.name(),
                channelCode(),
                "语义向量召回",
                "基于高维语义相似度召回候选片段，支持多知识库异构向量模型自动分组并行检索",
                true,
                Map.of("defaultWeight", RagConstants.DEFAULT_VECTOR_WEIGHT)
        );
    }

    /** 向量模型分组描述。 */
    private record ModelGroup(
            UUID embeddingModelId,
            List<UUID> kbIds,
            List<UUID> docIds,
            UUID sessionId
    ) {}

    /** 单组向量召回结果。 */
    private record GroupSearchOutcome(List<ScoredChunk> chunks, long embedMs, long vectorMs) {}

    /**
     * 根据知识库绑定的向量模型构建异构分组。
     *
     * @param ctx 在线检索上下文
     * @return 按向量模型键划分的模型分组映射
     */
    private Map<String, ModelGroup> buildModelGroups(RetrievalContext ctx) {
        Map<String, List<UUID>> modelToKbs = new LinkedHashMap<>();
        Map<String, UUID> keyToModelId = new LinkedHashMap<>();
        if (ctx.effectiveKbIds() != null && !ctx.effectiveKbIds().isEmpty()) {
            for (UUID kbId : ctx.effectiveKbIds()) {
                KnowledgeBaseEntity kb = ctx.authorizedKbMap() != null ? ctx.authorizedKbMap().get(kbId) : null;
                UUID modelId = kb != null ? kb.getEmbeddingModelId() : null;
                String key = modelId != null ? modelId.toString() : DEFAULT_MODEL_KEY;
                modelToKbs.computeIfAbsent(key, k -> new ArrayList<>()).add(kbId);
                keyToModelId.putIfAbsent(key, modelId);
            }
        }

        Map<String, ModelGroup> groups = new LinkedHashMap<>();
        boolean attachedDocOrSession = false;
        for (Map.Entry<String, List<UUID>> entry : modelToKbs.entrySet()) {
            String key = entry.getKey();
            boolean attachExtras = !attachedDocOrSession && DEFAULT_MODEL_KEY.equals(key);
            if (attachExtras) {
                attachedDocOrSession = true;
            }
            groups.put(key, new ModelGroup(
                    keyToModelId.get(key),
                    entry.getValue(),
                    attachExtras ? ctx.effectiveDocIds() : List.of(),
                    attachExtras ? ctx.sessionId() : null
            ));
        }
        boolean hasDocOrSession = (ctx.effectiveDocIds() != null && !ctx.effectiveDocIds().isEmpty())
                || ctx.sessionId() != null;
        if (!attachedDocOrSession && hasDocOrSession) {
            groups.put("DOC_OR_SESSION_DEFAULT", new ModelGroup(
                    null, List.of(), ctx.effectiveDocIds(), ctx.sessionId()
            ));
        }
        return groups;
    }

    /**
     * 执行单个向量模型分组的向量化与数据库相似度查询。
     *
     * @param user  当前用户上下文
     * @param ctx   在线检索上下文
     * @param group 目标向量模型分组
     * @return 该分组的候选切片与耗时统计
     */
    private GroupSearchOutcome executeGroupSearch(UserContext user, RetrievalContext ctx, ModelGroup group) {
        UserContextHolder.set(user);
        try {
            long t0 = System.currentTimeMillis();
            EmbeddingClient.QueryEmbeddingResult embedRes = embeddingClient.embedQueryWithDimension(
                    ctx.query(), group.embeddingModelId(), user.tenantId());
            long embedMs = System.currentTimeMillis() - t0;
            if (embedRes == null || embedRes.vectorLiteral() == null) {
                return new GroupSearchOutcome(List.of(), embedMs, 0L);
            }

            // 若查询向量维度与标准局部 HNSW 索引维度匹配，传入维度走局部索引加速
            Integer queryDim = embedRes.dimension();
            Integer indexDim = (queryDim != null && RagConstants.INDEXED_VECTOR_DIMENSIONS.contains(queryDim))
                    ? queryDim
                    : null;

            long t1 = System.currentTimeMillis();
            List<Map<String, Object>> rows = chunkMapper.searchByVector(new DocumentChunkMapper.VectorSearchParam(
                    user.tenantId(), user.userId(), embedRes.vectorLiteral(), indexDim,
                    group.kbIds(), group.docIds(), group.sessionId(), ctx.candidateLimit()
            ));
            long vectorMs = System.currentTimeMillis() - t1;

            List<ScoredChunk> chunks = new ArrayList<>(rows.size());
            for (Map<String, Object> row : rows) {
                ScoredChunk chunk = ScoredChunkMapperSupport.fromRow(row);
                double score = row.get("vec_score") instanceof Number n ? Math.max(0.0, n.doubleValue()) : 0.0;
                chunk.setVectorScore(score);
                chunks.add(chunk);
            }
            return new GroupSearchOutcome(chunks, embedMs, vectorMs);
        } catch (Exception ex) {
            log.warn("语义向量分组召回异常（已安全跳过该组）: modelId={}, reason={}",
                    group.embeddingModelId(), ex.getMessage());
            return new GroupSearchOutcome(List.of(), 0L, 0L);
        } finally {
            UserContextHolder.clear();
        }
    }
}
