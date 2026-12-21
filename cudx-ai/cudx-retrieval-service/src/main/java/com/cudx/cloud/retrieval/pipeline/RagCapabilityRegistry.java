package com.cudx.cloud.retrieval.pipeline;

import com.cudx.cloud.retrieval.chunker.ChunkingStrategy;
import com.cudx.cloud.retrieval.enricher.ChunkEnricher;
import com.cudx.cloud.retrieval.fusion.ScoreFusionStrategy;
import com.cudx.cloud.retrieval.model.RagCapabilityDescriptor;
import com.cudx.cloud.retrieval.parser.DocumentParser;
import com.cudx.cloud.retrieval.postprocessor.RetrievalPostProcessor;
import com.cudx.cloud.retrieval.retriever.Retriever;
import com.cudx.cloud.retrieval.tokenizer.TextTokenizer;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * RAG 扩展算子能力自描述注册表。
 * <p>
 * 自动汇总当前服务内已装配的全部 SPI 算子（解析器、切片策略、上下文增强器、分词器、召回器、融合策略、后处理器），
 * 面向前端动态展示能力元信息，同时为后续接入统一工作流双模式底座提供节点发现契约。
 */
@Component
public class RagCapabilityRegistry {

    private final List<DocumentParser> parsers;
    private final List<ChunkingStrategy> chunkers;
    private final List<ChunkEnricher> enrichers;
    private final List<TextTokenizer> tokenizers;
    private final List<Retriever> retrievers;
    private final List<ScoreFusionStrategy> fusionStrategies;
    private final List<RetrievalPostProcessor> postProcessors;

    /**
     * 构造能力自描述注册表（Spring 自动注入全部 SPI 实现）。
     */
    public RagCapabilityRegistry(List<DocumentParser> parsers,
                                 List<ChunkingStrategy> chunkers,
                                 List<ChunkEnricher> enrichers,
                                 List<TextTokenizer> tokenizers,
                                 List<Retriever> retrievers,
                                 List<ScoreFusionStrategy> fusionStrategies,
                                 List<RetrievalPostProcessor> postProcessors) {
        this.parsers = parsers.stream().sorted(Comparator.comparingInt(DocumentParser::order)).toList();
        this.chunkers = List.copyOf(chunkers);
        this.enrichers = enrichers.stream().sorted(Comparator.comparingInt(ChunkEnricher::order)).toList();
        this.tokenizers = List.copyOf(tokenizers);
        this.retrievers = List.copyOf(retrievers);
        this.fusionStrategies = List.copyOf(fusionStrategies);
        this.postProcessors = postProcessors.stream().sorted(Comparator.comparingInt(RetrievalPostProcessor::order)).toList();
    }

    /**
     * 导出按类别分组的 RAG 算子能力清单。
     *
     * @return 分类能力描述映射
     */
    public Map<String, List<RagCapabilityDescriptor>> listCapabilities() {
        Map<String, List<RagCapabilityDescriptor>> result = new LinkedHashMap<>();
        result.put("parsers", parsers.stream().map(DocumentParser::describe).toList());
        result.put("chunkers", chunkers.stream().map(ChunkingStrategy::describe).toList());
        result.put("enrichers", enrichers.stream().map(ChunkEnricher::describe).toList());
        result.put("tokenizers", tokenizers.stream().map(TextTokenizer::describe).toList());
        result.put("retrievers", retrievers.stream().map(Retriever::describe).toList());
        result.put("fusionStrategies", fusionStrategies.stream().map(ScoreFusionStrategy::describe).toList());
        result.put("postProcessors", postProcessors.stream().map(RetrievalPostProcessor::describe).toList());
        return result;
    }
}
