package com.cudx.cloud.retrieval.enricher;

import com.cudx.cloud.retrieval.enums.ChunkType;
import com.cudx.cloud.retrieval.enums.RagPipelineStage;
import com.cudx.cloud.retrieval.model.ChunkDraft;
import com.cudx.cloud.retrieval.model.KbIngestionConfig;
import com.cudx.cloud.retrieval.model.ParsedDocument;
import com.cudx.cloud.retrieval.model.RagCapabilityDescriptor;
import com.cudx.cloud.retrieval.tokenizer.TextTokenizer;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 上下文面包屑前缀增强器（Contextual Retrieval 轻量内置实现）。
 * <p>
 * 将文档名称、章节标题路径及页码锚点注入 {@code indexContent}（仅用于向量化与多语言词法建索），
 * 同时保持 {@code content} 为原始纯净正文，有效解决切片脱离上下文后的代词指代不明与章节丢失问题。
 */
@Component
public class BreadcrumbPrefixEnricher implements ChunkEnricher {

    private static final String CODE = "BREADCRUMB_PREFIX";

    private final TextTokenizer tokenizer;

    /**
     * 构造上下文面包屑前缀增强器。
     *
     * @param tokenizer 多语言分词与 Token 估算器
     */
    public BreadcrumbPrefixEnricher(TextTokenizer tokenizer) {
        this.tokenizer = tokenizer;
    }

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public int order() {
        return 10;
    }

    @Override
    public List<ChunkDraft> enrich(ParsedDocument document, List<ChunkDraft> drafts, KbIngestionConfig config) {
        if (drafts == null || drafts.isEmpty()) {
            return List.of();
        }
        KbIngestionConfig effective = config != null ? config : KbIngestionConfig.defaults();
        if (!effective.contextPrefixEnabled()) {
            return drafts;
        }
        String docName = document != null && document.fileName() != null ? document.fileName().trim() : "";
        List<ChunkDraft> enriched = new ArrayList<>(drafts.size());
        for (ChunkDraft draft : drafts) {
            if (draft.chunkType() == ChunkType.PARENT) {
                // 父块仅承载展示上下文，不单独向量化建索
                enriched.add(draft);
                continue;
            }
            String prefix = buildContextPrefix(docName, draft.headingPath(), draft.pageNo());
            if (prefix.isEmpty()) {
                enriched.add(draft);
                continue;
            }
            String baseIndex = draft.effectiveIndexContent();
            String mergedIndex = baseIndex.startsWith(prefix) ? baseIndex : (prefix + "\n" + baseIndex);
            enriched.add(draft.withIndexContent(mergedIndex, tokenizer.estimateTokens(mergedIndex)));
        }
        return enriched;
    }

    @Override
    public RagCapabilityDescriptor describe() {
        return new RagCapabilityDescriptor(
                RagPipelineStage.ENRICHER.name(),
                CODE,
                "上下文锚点增强",
                "建索阶段自动注入文档名、章节路径与页码信息，同时保留展示原文纯净",
                true,
                Map.of("defaultEnabled", true)
        );
    }

    /**
     * 构造结构化上下文前缀锚点文本。
     *
     * @param docName     文档名称
     * @param headingPath 章节标题路径
     * @param pageNo      来源页码（可为空）
     * @return 拼接后的上下文锚点前缀字符串；无有效元数据时返回空字符串
     */
    private String buildContextPrefix(String docName, List<String> headingPath, Integer pageNo) {
        List<String> segments = new ArrayList<>();
        if (!docName.isEmpty()) {
            segments.add("文档：" + docName);
        }
        if (headingPath != null && !headingPath.isEmpty()) {
            segments.add("章节：" + String.join(" > ", headingPath));
        }
        if (pageNo != null && pageNo > 0) {
            segments.add("第 " + pageNo + " 页");
        }
        if (segments.isEmpty()) {
            return "";
        }
        return "【" + String.join(" | ", segments) + "】";
    }
}
