package com.cudx.cloud.retrieval.pipeline;

import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.retrieval.client.RerankClient;
import com.cudx.cloud.retrieval.constant.RagConstants;
import com.cudx.cloud.retrieval.fusion.ScoreFusionStrategy;
import com.cudx.cloud.retrieval.model.KbRetrievalConfig;
import com.cudx.cloud.retrieval.model.RetrievalContext;
import com.cudx.cloud.retrieval.model.ScoredChunk;
import com.cudx.cloud.retrieval.postprocessor.RetrievalPostProcessor;
import com.cudx.cloud.retrieval.retriever.Retriever;
import com.cudx.cloud.retrieval.router.LightweightQueryRouter;
import com.cudx.cloud.retrieval.router.QueryRouter;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 在线混合检索管线编排器（Retrieval Pipeline）。
 * <p>
 * 使用 Java 21 虚拟线程并发执行所有已注册的 {@link Retriever} 召回器，
 * 依次完成加权多路融合、精排前去重、动态模型 Rerank 精排以及精排后阈值截断与邻接窗口上下文扩展。
 */
@Slf4j
@Component
public class RetrievalPipeline {

    /**
     * 在线检索管线执行结果（含最终候选与全链路分阶段诊断指标）。
     *
     * @param hits    最终命中的候选切片列表（已按 topK 截断）
     * @param metrics 分阶段耗时与诊断指标
     */
    public record RetrievalResult(
            List<ScoredChunk> hits,
            Map<String, Object> metrics
    ) {}

    private final List<Retriever> retrievers;
    private final ScoreFusionStrategy fusionStrategy;
    private final RerankClient rerankClient;
    private final List<RetrievalPostProcessor> preRerankProcessors;
    private final List<RetrievalPostProcessor> postRerankProcessors;
    private QueryRouter queryRouter = new LightweightQueryRouter();

    private final ExecutorService retrievalExecutor = UserContextHolder.wrapExecutor(
            Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("cudx-rag-retrieve-", 0).factory())
    );

    /**
     * 构造在线混合检索管线编排器。
     */
    public RetrievalPipeline(List<Retriever> retrievers,
                             ScoreFusionStrategy fusionStrategy,
                             RerankClient rerankClient,
                             List<RetrievalPostProcessor> postProcessors) {
        this.retrievers = List.copyOf(retrievers);
        this.fusionStrategy = fusionStrategy;
        this.rerankClient = rerankClient;
        List<RetrievalPostProcessor> sorted = postProcessors.stream()
                .sorted(Comparator.comparingInt(RetrievalPostProcessor::order))
                .toList();
        this.preRerankProcessors = sorted.stream()
                .filter(p -> p.stage() == RetrievalPostProcessor.Stage.PRE_RERANK)
                .toList();
        this.postRerankProcessors = sorted.stream()
                .filter(p -> p.stage() == RetrievalPostProcessor.Stage.POST_RERANK)
                .toList();
    }

    /** 注入可插拔查询路由与改写器（未注册自定义实现时使用内置轻量路由器）。 */
    @Autowired(required = false)
    public void setQueryRouter(QueryRouter queryRouter) {
        if (queryRouter != null) {
            this.queryRouter = queryRouter;
        }
    }

    /** 容器销毁时优雅关闭虚拟线程执行器。 */
    @PreDestroy
    public void shutdown() {
        retrievalExecutor.shutdown();
    }

    /**
     * 执行完整的多路召回、加权融合、可选动态精排与后处理链。
     *
     * @param context 在线检索上下文
     * @return 命中候选与诊断指标
     */
    public RetrievalResult execute(RetrievalContext context) {
        long totalStart = System.currentTimeMillis();
        UserContext user = context.userContext();
        KbRetrievalConfig rawCfg = context.retrievalConfig() != null ? context.retrievalConfig() : KbRetrievalConfig.defaults();

        // 0. 查询意图路由与复合问题拆解
        QueryRouter.QueryRoutePlan routePlan = queryRouter.route(context);
        KbRetrievalConfig effectiveCfg = new KbRetrievalConfig(
                routePlan.effectiveVectorWeight(),
                routePlan.effectiveKeywordWeight(),
                rawCfg.minScoreThreshold(),
                rawCfg.adjacentWindow(),
                rawCfg.enableRerank()
        );
        boolean effectiveEnableRerank = context.enableRerank() && !routePlan.skipRerank();
        List<String> recallQueries = (routePlan.subQueries() != null && !routePlan.subQueries().isEmpty())
                ? routePlan.subQueries() : List.of(context.query());

        // 1. 虚拟线程并行执行所有召回器（复合多跳时并发执行拆解后的多路子查询并按最高分合并）
        List<CompletableFuture<Retriever.RetrievalChannelResult>> futures = new ArrayList<>(retrievers.size() * recallQueries.size());
        for (String subQuery : recallQueries) {
            RetrievalContext subCtx = withSubQuery(context, subQuery, effectiveCfg);
            for (Retriever retriever : retrievers) {
                futures.add(CompletableFuture.supplyAsync(
                        UserContextHolder.wrapSupplier(() -> retriever.retrieve(subCtx)),
                        retrievalExecutor
                ));
            }
        }

        Map<String, Map<String, ScoredChunk>> mergedByChannel = new LinkedHashMap<>();
        long embedMs = 0L;
        long vectorMs = 0L;
        long keywordMs = 0L;
        String tsQueryExpr = "";

        for (CompletableFuture<Retriever.RetrievalChannelResult> future : futures) {
            Retriever.RetrievalChannelResult res = future.join();
            Map<String, ScoredChunk> channelMap = mergedByChannel.computeIfAbsent(res.channelCode(), k -> new LinkedHashMap<>());
            mergeChannelChunks(channelMap, res.channelCode(), res.chunks());
            if (RagConstants.CHANNEL_VECTOR.equals(res.channelCode())) {
                embedMs = Math.max(embedMs, asLong(res.metrics().get("embedMs")));
                vectorMs = Math.max(vectorMs, asLong(res.metrics().get("vectorMs")));
            } else if (RagConstants.CHANNEL_LEXICAL.equals(res.channelCode())) {
                keywordMs = Math.max(keywordMs, asLong(res.metrics().get("keywordMs")));
                Object expr = res.metrics().get("tsQueryExpr");
                if (tsQueryExpr.isEmpty() && expr != null) {
                    tsQueryExpr = expr.toString();
                }
            }
        }

        Map<String, List<ScoredChunk>> channelResults = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, ScoredChunk>> entry : mergedByChannel.entrySet()) {
            List<ScoredChunk> sortedChannel = new ArrayList<>(entry.getValue().values());
            boolean isVector = RagConstants.CHANNEL_VECTOR.equals(entry.getKey());
            sortedChannel.sort(Comparator.comparingDouble(
                    (ScoredChunk c) -> isVector ? c.getVectorScore() : c.getKeywordScore()
            ).reversed());
            channelResults.put(entry.getKey(), sortedChannel);
        }
        int vectorHits = channelResults.getOrDefault(RagConstants.CHANNEL_VECTOR, List.of()).size();
        int keywordHits = channelResults.getOrDefault(RagConstants.CHANNEL_LEXICAL, List.of()).size();

        // 2. 置信度加权 RRF 融合
        List<ScoredChunk> candidates = fusionStrategy.fuse(channelResults, effectiveCfg);

        // 3. 精排前后处理器（父块去重等）
        RetrievalContext effectiveCtx = withSubQuery(context, context.query(), effectiveCfg);
        for (RetrievalPostProcessor processor : preRerankProcessors) {
            candidates = processor.process(candidates, effectiveCtx);
        }

        // 4. 可选动态模型精排（优先使用知识库 rerank_model_id 或租户默认 RERANK 模型）
        long rerankMs = 0L;
        boolean rerankApplied = false;
        String rerankMessage = routePlan.skipRerank() && context.enableRerank() ? routePlan.routeReason() : "";
        if (effectiveEnableRerank && !candidates.isEmpty()) {
            long t0 = System.currentTimeMillis();
            List<ScoredChunk> rerankPool = new ArrayList<>(candidates.subList(0, Math.min(candidates.size(), context.candidateLimit())));
            try {
                List<String> docs = rerankPool.stream().map(ScoredChunk::effectiveContent).toList();
                RerankClient.RerankResult rerankResult = rerankClient.rerankDynamic(new RerankClient.RerankRequest(
                        context.query(), docs, context.rerankModelId(), user.tenantId(), context.rerankUrlOverride()
                ));
                Map<Integer, Double> scores = rerankResult.scores();
                if (!scores.isEmpty()) {
                    for (int i = 0; i < rerankPool.size(); i++) {
                        Double rs = scores.get(i);
                        if (rs != null) {
                            rerankPool.get(i).setRerankScore(rs);
                            rerankPool.get(i).setFinalScore(rs);
                        }
                    }
                    rerankPool.sort(Comparator.comparingDouble(ScoredChunk::getFinalScore).reversed());
                    candidates = rerankPool;
                    rerankApplied = true;
                    String label = rerankResult.modelLabel();
                    rerankMessage = (label != null && !label.isBlank())
                            ? "精排已生效（" + label + "）"
                            : "精排已生效";
                } else {
                    rerankMessage = "精排未返回有效分值，已回退融合排序";
                }
            } catch (Exception ex) {
                log.warn("Rerank failed, falling back to weighted RRF: {}", ex.getMessage());
                rerankMessage = sanitizeRerankFallbackMessage(ex);
            }
            rerankMs = System.currentTimeMillis() - t0;
        }

        // 5. 精排后处理器（相关性阈值截断、邻接窗口上下文扩展等）
        int beforePostCount = candidates.size();
        for (RetrievalPostProcessor processor : postRerankProcessors) {
            candidates = processor.process(candidates, effectiveCtx);
        }
        int filteredCount = Math.max(0, beforePostCount - candidates.size());

        List<ScoredChunk> finalHits = candidates.stream().limit(context.topK()).toList();
        long totalMs = System.currentTimeMillis() - totalStart;

        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("totalMs", totalMs);
        metrics.put("embedMs", embedMs);
        metrics.put("vectorMs", vectorMs);
        metrics.put("keywordMs", keywordMs);
        metrics.put("rerankMs", rerankMs);
        metrics.put("rerankApplied", rerankApplied);
        metrics.put("rerankMessage", rerankMessage);
        metrics.put("vectorHits", vectorHits);
        metrics.put("keywordHits", keywordHits);
        metrics.put("filteredByThreshold", filteredCount);
        metrics.put("vectorWeight", effectiveCfg.resolvedVectorWeight());
        metrics.put("keywordWeight", effectiveCfg.resolvedKeywordWeight());
        metrics.put("minScoreThreshold", effectiveCfg.resolvedMinScoreThreshold());
        metrics.put("adjacentWindow", effectiveCfg.resolvedAdjacentWindow());
        metrics.put("tsQueryExpr", tsQueryExpr);
        metrics.put("queryIntent", routePlan.intent().name());
        metrics.put("subQueries", recallQueries);
        metrics.put("rerankSkippedByRouter", routePlan.skipRerank() && context.enableRerank());
        metrics.put("routeReason", routePlan.routeReason());

        return new RetrievalResult(finalHits, metrics);
    }

    /** 派生携带指定子查询与路由后检索配置的上下文副本。 */
    private RetrievalContext withSubQuery(RetrievalContext origin, String subQuery, KbRetrievalConfig effectiveCfg) {
        return new RetrievalContext(
                origin.userContext(), subQuery, origin.effectiveKbIds(), origin.effectiveDocIds(),
                origin.sessionId(), origin.authorizedKbMap(), effectiveCfg, origin.topK(),
                origin.candidateLimit(), origin.enableRerank(), origin.rerankUrlOverride(), origin.rerankModelId()
        );
    }

    /** 合并多路子查询在同一通道召回的候选切片（同 chunkId 保留该通道最高原始相关性分）。 */
    private void mergeChannelChunks(Map<String, ScoredChunk> target, String channelCode, List<ScoredChunk> incoming) {
        boolean isVector = RagConstants.CHANNEL_VECTOR.equals(channelCode);
        for (ScoredChunk chunk : incoming) {
            ScoredChunk existing = target.get(chunk.getChunkId());
            if (existing == null) {
                target.put(chunk.getChunkId(), chunk);
                continue;
            }
            double oldScore = isVector ? existing.getVectorScore() : existing.getKeywordScore();
            double newScore = isVector ? chunk.getVectorScore() : chunk.getKeywordScore();
            if (newScore > oldScore) {
                target.put(chunk.getChunkId(), chunk);
            }
        }
    }

    /** 安全读取长整型耗时指标。 */
    private long asLong(Object val) {
        return val instanceof Number n ? n.longValue() : 0L;
    }

    /** 将精排调用底层异常脱敏为业务可读降级说明，严禁向终端暴露内网地址、端口或底层异常栈。 */
    private String sanitizeRerankFallbackMessage(Exception ex) {
        String raw = ex.getMessage() != null ? ex.getMessage() : "";
        if (raw.contains("404") || raw.contains("Not Found")) {
            return "当前精排模型服务端点暂不支持精排协议，已自动降级为混合融合排序";
        }
        if (raw.contains("401") || raw.contains("403")) {
            return "精排模型鉴权失败，已自动降级为混合融合排序";
        }
        if (raw.contains("timed out") || raw.contains("Timeout")) {
            return "精排模型响应超时，已自动降级为混合融合排序";
        }
        return "精排服务暂不可用，已自动降级为混合融合排序";
    }
}
