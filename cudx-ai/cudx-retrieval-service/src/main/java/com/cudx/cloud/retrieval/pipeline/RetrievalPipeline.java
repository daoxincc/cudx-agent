package com.cudx.cloud.retrieval.pipeline;

import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.retrieval.client.RerankClient;
import com.cudx.cloud.retrieval.constant.RagConstants;
import com.cudx.cloud.retrieval.constant.RagEvalConstants;
import com.cudx.cloud.retrieval.fusion.ScoreFusionStrategy;
import com.cudx.cloud.retrieval.model.CandidateTrace;
import com.cudx.cloud.retrieval.model.ChannelRankEntry;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

    /**
     * 含全链路采样追踪的检索执行结果（供评测与错误分析使用）。
     *
     * @param hits           最终命中的候选切片列表（已按阈值与 topK 截断）
     * @param metrics        分阶段耗时与路由诊断指标
     * @param topCandidates  精排后（阈值过滤前）采样保存的 Top-N 候选明细
     * @param vectorChannel  向量单路召回排名索引
     * @param lexicalChannel 词法单路召回排名索引
     * @param fusedChannel   多路融合阶段排名索引
     */
    public record TraceRetrievalResult(
            List<ScoredChunk> hits,
            Map<String, Object> metrics,
            List<CandidateTrace> topCandidates,
            List<ChannelRankEntry> vectorChannel,
            List<ChannelRankEntry> lexicalChannel,
            List<ChannelRankEntry> fusedChannel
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
        TraceRetrievalResult traced = executeInternal(context, false, 0);
        return new RetrievalResult(traced.hits(), traced.metrics());
    }

    /**
     * 执行完整检索并采集 Top-N 候选全链路打分与各单路排名索引（用于 RAG 评测与错误分析）。
     *
     * @param context   在线检索上下文
     * @param traceTopN 采样保存的候选条数上限（默认 20）
     * @return 包含全链路采样快照与各单路排名索引的检索结果
     */
    public TraceRetrievalResult executeWithTrace(RetrievalContext context, int traceTopN) {
        int safeTopN = Math.max(RagEvalConstants.MIN_TRACE_TOP_N,
                Math.min(traceTopN > 0 ? traceTopN : RagEvalConstants.DEFAULT_TRACE_TOP_N, RagEvalConstants.MAX_TRACE_TOP_N));
        return executeInternal(context, true, safeTopN);
    }

    /**
     * 统一内部执行引擎：通过 collectTrace 控制是否采集全链路候选与通道快照。
     *
     * @param context      在线检索上下文
     * @param collectTrace 是否采集全链路候选与通道快照
     * @param traceTopN    采样保存的候选条数上限
     * @return 包含最终命中结果与可选追踪快照的检索结果
     */
    private TraceRetrievalResult executeInternal(RetrievalContext context, boolean collectTrace, int traceTopN) {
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
                rawCfg.enableRerank(),
                rawCfg.defaultTopK(),
                rawCfg.rerankTopN(),
                rawCfg.maxChunksPerDoc()
        );
        boolean effectiveEnableRerank = context.enableRerank() && !routePlan.skipRerank();
        List<String> recallQueries = (routePlan.subQueries() != null && !routePlan.subQueries().isEmpty())
                ? routePlan.subQueries() : List.of(context.query());

        // 1. 虚拟线程并行执行已启用的召回器（0 权重通道直接短路跳过，避免无效 IO 与向量计算开销）
        List<CompletableFuture<Retriever.RetrievalChannelResult>> futures = new ArrayList<>(retrievers.size() * recallQueries.size());
        for (String subQuery : recallQueries) {
            RetrievalContext subCtx = withSubQuery(context, subQuery, effectiveCfg);
            for (Retriever retriever : retrievers) {
                if (isChannelDisabled(retriever.channelCode(), effectiveCfg)) {
                    continue;
                }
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

        // 按通道汇总多子查询召回结果并按各通道主分数降序重排，避免低分重复命中挤占前排
        Map<String, List<ScoredChunk>> channelResults = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, ScoredChunk>> entry : mergedByChannel.entrySet()) {
            List<ScoredChunk> sortedChannel = new ArrayList<>(entry.getValue().values());
            boolean isVector = RagConstants.CHANNEL_VECTOR.equals(entry.getKey());
            sortedChannel.sort(Comparator.comparingDouble(
                    (ScoredChunk c) -> isVector ? c.getVectorScore() : c.getKeywordScore()
            ).reversed());
            channelResults.put(entry.getKey(), sortedChannel);
        }
        List<ScoredChunk> vectorList = channelResults.getOrDefault(RagConstants.CHANNEL_VECTOR, List.of());
        List<ScoredChunk> lexicalList = channelResults.getOrDefault(RagConstants.CHANNEL_LEXICAL, List.of());
        int vectorHits = vectorList.size();
        int keywordHits = lexicalList.size();

        // 2. 置信度加权 RRF 融合
        List<ScoredChunk> fusedList = fusionStrategy.fuse(channelResults, effectiveCfg);
        List<ScoredChunk> candidates = fusedList;

        // 3. 精排前后处理器（父块去重等）
        RetrievalContext effectiveCtx = withSubQuery(context, context.query(), effectiveCfg);
        for (RetrievalPostProcessor processor : preRerankProcessors) {
            candidates = processor.process(candidates, effectiveCtx);
        }

        // 4. 可选动态模型精排（优先使用知识库 rerank_model_id 或租户默认 RERANK 模型）
        long rerankMs = 0L;
        boolean rerankApplied = false;
        int rerankPoolSize = 0;
        String rerankMessage = routePlan.skipRerank() && context.enableRerank() ? routePlan.routeReason() : "";
        if (effectiveEnableRerank && !candidates.isEmpty()) {
            long t0 = System.currentTimeMillis();
            int configuredPool = effectiveCfg.resolvedRerankTopN(context.topK());
            int targetPool = collectTrace ? Math.max(configuredPool, traceTopN) : configuredPool;
            int poolSize = Math.min(candidates.size(), targetPool);
            rerankPoolSize = poolSize;
            List<ScoredChunk> rerankPool = new ArrayList<>(candidates.subList(0, poolSize));
            try {
                List<String> docs = rerankPool.stream().map(ScoredChunk::effectiveContent).toList();
                RerankClient.RerankResult rerankResult = rerankClient.rerankDynamic(new RerankClient.RerankRequest(
                        context.query(), docs, context.rerankModelId(), user.tenantId(), context.rerankUrlOverride()
                ));
                Map<Integer, Double> scores = rerankResult.scores();
                // 按模型返回的相关性分值覆盖最终得分并重新排序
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
                log.warn("精排调用失败，已回退至加权 RRF 融合排序: reason={}", ex.getMessage());
                rerankMessage = sanitizeRerankFallbackMessage(ex);
            }
            rerankMs = System.currentTimeMillis() - t0;
        }

        // 5. 精排后处理器（相关性阈值截断、邻接窗口上下文扩展等）
        List<ScoredChunk> beforePostCandidates = collectTrace ? new ArrayList<>(candidates) : List.of();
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
        metrics.put("rerankPoolSize", rerankPoolSize);
        metrics.put("maxChunksPerDoc", effectiveCfg.resolvedMaxChunksPerDoc());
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

        if (!collectTrace) {
            return new TraceRetrievalResult(finalHits, metrics, List.of(), List.of(), List.of(), List.of());
        }

        List<ChannelRankEntry> vectorEntries = toChannelEntries(vectorList, true);
        List<ChannelRankEntry> lexicalEntries = toChannelEntries(lexicalList, false);
        List<ChannelRankEntry> fusedEntries = toFusedEntries(fusedList);
        List<CandidateTrace> topTraces = buildCandidateTraces(
                beforePostCandidates, candidates, finalHits,
                new ChannelTraceIndex(vectorEntries, lexicalEntries, fusedEntries, traceTopN)
        );
        return new TraceRetrievalResult(finalHits, metrics, topTraces, vectorEntries, lexicalEntries, fusedEntries);
    }

    /** 通道排名索引聚合记录（避免辅助方法参数超限）。 */
    private record ChannelTraceIndex(
            List<ChannelRankEntry> vectorEntries,
            List<ChannelRankEntry> lexicalEntries,
            List<ChannelRankEntry> fusedEntries,
            int traceTopN
    ) {}

    /**
     * 构建单路召回通道的排名索引列表。
     *
     * @param list     单路召回的候选切片列表
     * @param isVector 是否为向量召回通道
     * @return 通道排名索引列表
     */
    private List<ChannelRankEntry> toChannelEntries(List<ScoredChunk> list, boolean isVector) {
        List<ChannelRankEntry> result = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            ScoredChunk c = list.get(i);
            double score = isVector ? c.getVectorScore() : c.getKeywordScore();
            result.add(new ChannelRankEntry(c.getDocId(), c.getFileName(), c.getChunkId(), i + 1, score));
        }
        return result;
    }

    /**
     * 构建融合阶段的排名索引列表。
     *
     * @param fusedList 融合排序后的候选切片列表
     * @return 融合阶段排名索引列表
     */
    private List<ChannelRankEntry> toFusedEntries(List<ScoredChunk> fusedList) {
        List<ChannelRankEntry> result = new ArrayList<>(fusedList.size());
        for (int i = 0; i < fusedList.size(); i++) {
            ScoredChunk c = fusedList.get(i);
            result.add(new ChannelRankEntry(c.getDocId(), c.getFileName(), c.getChunkId(), i + 1, c.getNormalizedRrf()));
        }
        return result;
    }

    /**
     * 组装 Top-N 候选全链路采样打分快照列表。
     *
     * @param beforePost 精排后处理前的候选切片列表
     * @param afterPost  精排后处理后的候选切片列表
     * @param finalHits  最终截断后的 Top-K 命中列表
     * @param index      各通道排名索引与采样上限聚合对象
     * @return 候选全链路采样追踪列表
     */
    private List<CandidateTrace> buildCandidateTraces(List<ScoredChunk> beforePost,
                                                      List<ScoredChunk> afterPost,
                                                      List<ScoredChunk> finalHits,
                                                      ChannelTraceIndex index) {
        Map<String, ChannelRankEntry> vecMap = new HashMap<>(index.vectorEntries().size() * 2);
        for (ChannelRankEntry e : index.vectorEntries()) {
            vecMap.putIfAbsent(e.chunkId(), e);
        }
        Map<String, ChannelRankEntry> lexMap = new HashMap<>(index.lexicalEntries().size() * 2);
        for (ChannelRankEntry e : index.lexicalEntries()) {
            lexMap.putIfAbsent(e.chunkId(), e);
        }
        Map<String, ChannelRankEntry> fusedMap = new HashMap<>(index.fusedEntries().size() * 2);
        for (ChannelRankEntry e : index.fusedEntries()) {
            fusedMap.putIfAbsent(e.chunkId(), e);
        }
        Set<String> passedSet = new HashSet<>(afterPost.size() * 2);
        for (ScoredChunk c : afterPost) {
            passedSet.add(c.getChunkId());
        }
        Set<String> finalTopKSet = new HashSet<>(finalHits.size() * 2);
        for (ScoredChunk c : finalHits) {
            finalTopKSet.add(c.getChunkId());
        }

        // 优先遵循精排后处理（含多样性重排）的最终顺序，再按精排原序补齐被阈值过滤掉的候选，保证 finalRank 与 inFinalTopK 严格对齐
        List<ScoredChunk> orderedForTrace = new ArrayList<>(beforePost.size());
        Set<String> addedTraceIds = new HashSet<>(beforePost.size() * 2);
        for (ScoredChunk c : afterPost) {
            if (addedTraceIds.add(c.getChunkId())) {
                orderedForTrace.add(c);
            }
        }
        for (ScoredChunk c : beforePost) {
            if (addedTraceIds.add(c.getChunkId())) {
                orderedForTrace.add(c);
            }
        }

        int limit = Math.min(orderedForTrace.size(), index.traceTopN());
        List<CandidateTrace> traces = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            ScoredChunk c = orderedForTrace.get(i);
            ChannelRankEntry v = vecMap.get(c.getChunkId());
            ChannelRankEntry l = lexMap.get(c.getChunkId());
            ChannelRankEntry f = fusedMap.get(c.getChunkId());
            String rawText = c.effectiveContent();
            String snippet = rawText.length() > RagEvalConstants.CANDIDATE_SNIPPET_MAX_CHARS
                    ? rawText.substring(0, RagEvalConstants.CANDIDATE_SNIPPET_MAX_CHARS) + "..."
                    : rawText;
            traces.add(new CandidateTrace(
                    c.getChunkId(),
                    c.getDocId(),
                    c.getFileName(),
                    c.getChunkIndex(),
                    c.getHeadingPath(),
                    snippet,
                    v != null ? v.score() : null,
                    v != null ? v.rank() : null,
                    l != null ? l.score() : null,
                    l != null ? l.rank() : null,
                    f != null ? f.score() : c.getNormalizedRrf(),
                    f != null ? f.rank() : null,
                    c.getRerankScore(),
                    c.getFinalScore(),
                    i + 1,
                    passedSet.contains(c.getChunkId()),
                    finalTopKSet.contains(c.getChunkId()),
                    RagEvalConstants.RELEVANCE_IRRELEVANT,
                    null
            ));
        }
        return traces;
    }

    /**
     * 判断指定召回通道在当前生效配置下是否已通过 0 权重显式禁用。
     *
     * @param channelCode 召回通道编码
     * @param cfg         当前生效的知识库检索配置
     * @return 已禁用返回 {@code true}，否则返回 {@code false}
     */
    private boolean isChannelDisabled(String channelCode, KbRetrievalConfig cfg) {
        if (RagConstants.CHANNEL_VECTOR.equals(channelCode)) {
            return cfg.resolvedVectorWeight() <= 0.0;
        }
        if (RagConstants.CHANNEL_LEXICAL.equals(channelCode)) {
            return cfg.resolvedKeywordWeight() <= 0.0;
        }
        return false;
    }

    /**
     * 派生携带指定子查询与路由后检索配置的上下文副本。
     *
     * @param origin       原始检索上下文
     * @param subQuery     子查询文本
     * @param effectiveCfg 路由后生效的检索配置
     * @return 派生后的子查询检索上下文
     */
    private RetrievalContext withSubQuery(RetrievalContext origin, String subQuery, KbRetrievalConfig effectiveCfg) {
        return new RetrievalContext(
                origin.userContext(), subQuery, origin.effectiveKbIds(), origin.effectiveDocIds(),
                origin.sessionId(), origin.docKbIds(), origin.authorizedKbMap(), effectiveCfg, origin.topK(),
                origin.candidateLimit(), origin.enableRerank(), origin.rerankUrlOverride(), origin.rerankModelId()
        );
    }

    /**
     * 合并多路子查询在同一通道召回的候选切片（同 chunkId 保留该通道最高原始相关性分）。
     *
     * @param target      目标通道候选映射（键为 chunkId）
     * @param channelCode 召回通道编码
     * @param incoming    待合入的候选切片列表
     */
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

    /**
     * 安全读取长整型耗时指标。
     *
     * @param val 原始指标对象
     * @return 长整型数值，非数字时返回 {@code 0L}
     */
    private long asLong(Object val) {
        return val instanceof Number n ? n.longValue() : 0L;
    }

    /**
     * 将精排调用底层异常脱敏为业务可读降级说明，严禁向终端暴露内网地址、端口或底层异常栈。
     *
     * @param ex 精排调用抛出的原始异常
     * @return 脱敏后的业务可读降级提示文案
     */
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
