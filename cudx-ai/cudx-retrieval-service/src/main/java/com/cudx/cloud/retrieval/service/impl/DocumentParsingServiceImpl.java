package com.cudx.cloud.retrieval.service.impl;

import com.cudx.cloud.retrieval.chunker.ChunkingStrategy;
import com.cudx.cloud.retrieval.enums.ChunkStrategy;
import com.cudx.cloud.retrieval.enums.ChunkType;
import com.cudx.cloud.retrieval.model.ChunkDraft;
import com.cudx.cloud.retrieval.model.KbIngestionConfig;
import com.cudx.cloud.retrieval.model.ParsedDocument;
import com.cudx.cloud.retrieval.parser.DocumentParser;
import com.cudx.cloud.retrieval.parser.LocalStructuredDocumentParser;
import com.cudx.cloud.retrieval.service.DocumentParsingService;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 文档解析与多策略切块兼容门面服务。
 * <p>
 * 内部已全面委托给基于 Document IR 的 {@link LocalStructuredDocumentParser} 与 {@link ChunkingStrategy} SPI 实现，
 * 保持历史调用签名平滑兼容。
 */
@Service
public class DocumentParsingServiceImpl implements DocumentParsingService {

    private final LocalStructuredDocumentParser localParser;
    private final List<ChunkingStrategy> chunkingStrategies;

    /**
     * 构造文档解析与切块兼容门面服务。
     *
     * @param localParser        本地结构化文档解析器
     * @param chunkingStrategies 已注册切片策略集合
     */
    public DocumentParsingServiceImpl(LocalStructuredDocumentParser localParser,
                                      List<ChunkingStrategy> chunkingStrategies) {
        this.localParser = localParser;
        this.chunkingStrategies = List.copyOf(chunkingStrategies);
    }

    @Override
    public String extractText(String fileName, byte[] bytes) throws IOException {
        String ext = extractExtension(fileName);
        ParsedDocument doc = localParser.parse(new DocumentParser.ParseInput(
                fileName, ext, bytes, KbIngestionConfig.defaults()
        ));
        return doc.toPlainText();
    }

    @Override
    public List<String> chunkText(ChunkRequest request) {
        if (request == null || request.text() == null || request.text().isBlank()) {
            return List.of();
        }
        ChunkStrategy strategy = ChunkStrategy.parseOrDefault(request.strategy());
        String pseudoExt = strategy == ChunkStrategy.MARKDOWN ? "md" : "txt";
        ParsedDocument doc;
        try {
            doc = localParser.parse(new DocumentParser.ParseInput(
                    "inline." + pseudoExt, pseudoExt, request.text().getBytes(StandardCharsets.UTF_8),
                    KbIngestionConfig.defaults()
            ));
        } catch (IOException ex) {
            return List.of(request.text().trim());
        }
        ChunkingStrategy chunker = resolveStrategy(strategy);
        List<ChunkDraft> drafts = chunker.chunk(doc, new ChunkingStrategy.ChunkOptions(
                strategy, request.chunkSize(), request.chunkOverlap(),
                request.customDelimiter(), KbIngestionConfig.defaults()
        ));
        return drafts.stream()
                .filter(d -> d.chunkType() != ChunkType.PARENT)
                .map(ChunkDraft::content)
                .toList();
    }

    @Override
    public List<ParentChildChunk> chunkParentChild(String text, int chunkSize, int chunkOverlap) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        ParsedDocument doc;
        try {
            doc = localParser.parse(new DocumentParser.ParseInput(
                    "inline.txt", "txt", text.getBytes(StandardCharsets.UTF_8), KbIngestionConfig.defaults()
            ));
        } catch (IOException ex) {
            return List.of(new ParentChildChunk(0, text.trim(), text.trim()));
        }
        ChunkingStrategy chunker = resolveStrategy(ChunkStrategy.PARENT_CHILD);
        List<ChunkDraft> drafts = chunker.chunk(doc, new ChunkingStrategy.ChunkOptions(
                ChunkStrategy.PARENT_CHILD, chunkSize, chunkOverlap, null, KbIngestionConfig.defaults()
        ));
        Map<Integer, String> parentContents = new HashMap<>();
        for (ChunkDraft draft : drafts) {
            if (draft.chunkType() == ChunkType.PARENT && draft.parentLocalIndex() != null) {
                parentContents.put(draft.parentLocalIndex(), draft.content());
            }
        }
        List<ParentChildChunk> result = new ArrayList<>();
        for (ChunkDraft draft : drafts) {
            if (draft.chunkType() == ChunkType.CHILD) {
                int pIdx = draft.parentLocalIndex() != null ? draft.parentLocalIndex() : 0;
                String parentText = parentContents.getOrDefault(pIdx, draft.content());
                result.add(new ParentChildChunk(pIdx, parentText, draft.content()));
            }
        }
        return result;
    }

    @Override
    public List<String> chunkText(String text, int chunkSize, int chunkOverlap) {
        return chunkText(new ChunkRequest(text, ChunkStrategy.RECURSIVE.name(), chunkSize, chunkOverlap, null));
    }

    /**
     * 根据切片策略路由匹配实现。
     *
     * @param strategy 目标切块策略
     * @return 匹配的切片策略实现
     */
    private ChunkingStrategy resolveStrategy(ChunkStrategy strategy) {
        for (ChunkingStrategy item : chunkingStrategies) {
            if (item.supports(strategy)) {
                return item;
            }
        }
        return chunkingStrategies.getFirst();
    }

    /**
     * 提取小写文件扩展名。
     *
     * @param fileName 原始文件名
     * @return 小写文件扩展名（无扩展名时默认返回 {@code "txt"}）
     */
    private String extractExtension(String fileName) {
        if (fileName == null || !fileName.contains(".")) {
            return "txt";
        }
        return fileName.substring(fileName.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
    }
}
