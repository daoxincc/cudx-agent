package com.cudx.cloud.retrieval.postprocessor;

import com.cudx.cloud.retrieval.constant.RagConstants;
import com.cudx.cloud.retrieval.enums.RagPipelineStage;
import com.cudx.cloud.retrieval.mapper.DocumentChunkMapper;
import com.cudx.cloud.retrieval.model.KbRetrievalConfig;
import com.cudx.cloud.retrieval.model.RagCapabilityDescriptor;
import com.cudx.cloud.retrieval.model.RetrievalContext;
import com.cudx.cloud.retrieval.model.ScoredChunk;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 相邻切片窗口扩展后处理器（Sentence / Chunk Window Retrieval）。
 * <p>
 * 当知识库或本次检索配置了 {@code adjacentWindow > 0} 时，对最终保留的 TopK 标准切片自动拉取同文档
 * 前后 {@code ±adjacentWindow} 个相邻切片并按原文顺序合并，补全跨切片边界丢失的上下文。
 */
@Slf4j
@Component
public class AdjacentWindowPostProcessor implements RetrievalPostProcessor {

    private static final String CODE = "ADJACENT_WINDOW";

    private final DocumentChunkMapper chunkMapper;

    /**
     * 构造相邻切片窗口扩展后处理器。
     *
     * @param chunkMapper 切片数据访问接口
     */
    public AdjacentWindowPostProcessor(DocumentChunkMapper chunkMapper) {
        this.chunkMapper = chunkMapper;
    }

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public int order() {
        return 30;
    }

    @Override
    public List<ScoredChunk> process(List<ScoredChunk> candidates, RetrievalContext context) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        KbRetrievalConfig cfg = context.retrievalConfig() != null ? context.retrievalConfig() : KbRetrievalConfig.defaults();
        int window = cfg.resolvedAdjacentWindow();
        if (window <= 0) {
            return candidates;
        }
        String tenantId = context.userContext().tenantId();
        int expandCount = Math.min(candidates.size(), context.topK());

        for (int i = 0; i < expandCount; i++) {
            ScoredChunk chunk = candidates.get(i);
            // 父子分块本身已携带完整父上下文，无需再做标准邻接扩展
            if (chunk.isParentChild() || chunk.getDocId() == null) {
                continue;
            }
            try {
                UUID docUuid = UUID.fromString(chunk.getDocId());
                int minIdx = Math.max(0, chunk.getChunkIndex() - window);
                int maxIdx = chunk.getChunkIndex() + window;
                List<Map<String, Object>> neighbors = chunkMapper.selectAdjacentChunks(
                        new DocumentChunkMapper.AdjacentChunkQuery(tenantId, docUuid, minIdx, maxIdx)
                );
                if (neighbors.size() > 1) {
                    List<String> parts = new ArrayList<>(neighbors.size());
                    for (Map<String, Object> row : neighbors) {
                        Object textObj = row.get("content");
                        if (textObj != null && !textObj.toString().isBlank()) {
                            parts.add(textObj.toString().trim());
                        }
                    }
                    if (!parts.isEmpty()) {
                        chunk.setExpandedContent(String.join("\n\n", parts));
                        chunk.setAdjacentExpanded(true);
                    }
                }
            } catch (Exception ex) {
                log.warn("邻接切片上下文扩展失败（已保留原切片）: docId={}, chunkIndex={}, reason={}",
                        chunk.getDocId(), chunk.getChunkIndex(), ex.getMessage());
            }
        }
        return candidates;
    }

    @Override
    public RagCapabilityDescriptor describe() {
        return new RagCapabilityDescriptor(
                RagPipelineStage.POST_PROCESSOR.name(),
                CODE,
                "邻接切片上下文扩展",
                "对命中的标准切片自动拼接同文档前后相邻片段，减少跨块信息断裂",
                true,
                Map.of("order", order(), "maxWindow", RagConstants.MAX_ADJACENT_WINDOW)
        );
    }
}
