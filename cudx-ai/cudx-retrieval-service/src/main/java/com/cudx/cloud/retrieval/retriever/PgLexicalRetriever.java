package com.cudx.cloud.retrieval.retriever;

import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.retrieval.constant.RagConstants;
import com.cudx.cloud.retrieval.enums.RagPipelineStage;
import com.cudx.cloud.retrieval.mapper.DocumentChunkMapper;
import com.cudx.cloud.retrieval.model.RagCapabilityDescriptor;
import com.cudx.cloud.retrieval.model.RetrievalContext;
import com.cudx.cloud.retrieval.model.ScoredChunk;
import com.cudx.cloud.retrieval.tokenizer.TextTokenizer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 多语言词法全文召回器（默认关键词通道实现）。
 * <p>
 * 结合 {@link TextTokenizer} 对多语言混排问句分词并构造容错逻辑表达式，
 * 在数据库倒排索引与三元组相似度上执行高精度词法召回。
 */
@Slf4j
@Component
public class PgLexicalRetriever implements Retriever {

    private final TextTokenizer tokenizer;
    private final DocumentChunkMapper chunkMapper;

    /**
     * 构造多语言词法全文召回器。
     *
     * @param tokenizer   多语言分词器
     * @param chunkMapper 切片数据访问接口
     */
    public PgLexicalRetriever(TextTokenizer tokenizer, DocumentChunkMapper chunkMapper) {
        this.tokenizer = tokenizer;
        this.chunkMapper = chunkMapper;
    }

    @Override
    public String channelCode() {
        return RagConstants.CHANNEL_LEXICAL;
    }

    @Override
    public RetrievalChannelResult retrieve(RetrievalContext ctx) {
        long t0 = System.currentTimeMillis();
        UserContext user = ctx.userContext();
        String tsQueryExpr = tokenizer.toTsQueryExpression(ctx.query());
        String likePattern = "%" + ctx.query() + "%";
        try {
            List<Map<String, Object>> rows = chunkMapper.searchByKeyword(new DocumentChunkMapper.KeywordSearchParam(
                    user.tenantId(), user.userId(), ctx.query(), tsQueryExpr, likePattern,
                    ctx.effectiveKbIds(), ctx.effectiveDocIds(), ctx.sessionId(), ctx.candidateLimit()
            ));
            long elapsed = System.currentTimeMillis() - t0;
            List<ScoredChunk> chunks = new ArrayList<>(rows.size());
            for (Map<String, Object> row : rows) {
                ScoredChunk chunk = ScoredChunkMapperSupport.fromRow(row);
                double score = row.get("kw_score") instanceof Number n ? Math.max(0.0, n.doubleValue()) : 0.0;
                chunk.setKeywordScore(score);
                chunks.add(chunk);
            }
            return new RetrievalChannelResult(
                    channelCode(), chunks, elapsed, Map.of("keywordMs", elapsed, "tsQueryExpr", tsQueryExpr)
            );
        } catch (Exception ex) {
            long elapsed = System.currentTimeMillis() - t0;
            log.warn("多语言词法召回异常（已安全降级为空）: tsQuery={}, reason={}", tsQueryExpr, ex.getMessage());
            return new RetrievalChannelResult(channelCode(), List.of(), elapsed, Map.of("keywordMs", elapsed));
        }
    }

    @Override
    public RagCapabilityDescriptor describe() {
        return new RagCapabilityDescriptor(
                RagPipelineStage.RETRIEVER.name(),
                channelCode(),
                "多语言关键词召回",
                "基于多语言混排分词与容错倒排匹配精准召回专有名词、编号、代码标识符与原文关键词",
                true,
                Map.of("defaultWeight", RagConstants.DEFAULT_KEYWORD_WEIGHT, "tokenizer", tokenizer.code())
        );
    }
}
