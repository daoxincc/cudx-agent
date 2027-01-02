package com.cudx.cloud.retrieval.pipeline;

import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.retrieval.chunker.ChunkingStrategy;
import com.cudx.cloud.retrieval.client.EmbeddingClient;
import com.cudx.cloud.retrieval.enricher.ChunkEnricher;
import com.cudx.cloud.retrieval.enums.ChunkStrategy;
import com.cudx.cloud.retrieval.enums.ChunkType;
import com.cudx.cloud.retrieval.enums.ParseMode;
import com.cudx.cloud.retrieval.mapper.DocumentChunkMapper;
import com.cudx.cloud.retrieval.model.ChunkDraft;
import com.cudx.cloud.retrieval.model.KbIngestionConfig;
import com.cudx.cloud.retrieval.model.ParsedDocument;
import com.cudx.cloud.retrieval.parser.DocumentParser;
import com.cudx.cloud.retrieval.tokenizer.TextTokenizer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 离线文档摄取管线编排器（Ingestion Pipeline）。
 * <p>
 * 按无状态 SPI 链依次执行：
 * {@code DocumentParser（结构化解析 IR） -> ChunkingStrategy（结构感知/父子切片） -> ChunkEnricher 链（上下文锚点增强）
 * -> EmbeddingClient（批量向量化与维度探测）+ TextTokenizer（多语言分词） -> 解耦持久化}。
 */
@Slf4j
@Component
public class IngestionPipeline {

    /**
     * 离线文档摄取请求参数对象。
     *
     * @param tenantId         租户标识
     * @param ownerOrgId       归属组织 ID（可为空）
     * @param kbId             所属知识库 ID（可为空）
     * @param docId            文档 ID
     * @param sessionId        会话 ID（可为空）
     * @param embeddingModelId 向量模型 ID（可为空）
     * @param fileName         原始文件名
     * @param fileType         文件扩展名（小写）
     * @param bytes            原始文件字节数组
     * @param chunkStrategy    目标切块策略
     * @param chunkDelimiter   自定义分隔符
     * @param chunkSize        目标块大小
     * @param chunkOverlap     相邻重叠大小
     * @param ingestionConfig  知识库摄取配置
     */
    public record IngestCommand(
            String tenantId,
            UUID ownerOrgId,
            UUID kbId,
            UUID docId,
            UUID sessionId,
            UUID embeddingModelId,
            String fileName,
            String fileType,
            byte[] bytes,
            ChunkStrategy chunkStrategy,
            String chunkDelimiter,
            int chunkSize,
            int chunkOverlap,
            KbIngestionConfig ingestionConfig
    ) {
        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof IngestCommand other)) {
                return false;
            }
            return chunkSize == other.chunkSize
                    && chunkOverlap == other.chunkOverlap
                    && Objects.equals(tenantId, other.tenantId)
                    && Objects.equals(ownerOrgId, other.ownerOrgId)
                    && Objects.equals(kbId, other.kbId)
                    && Objects.equals(docId, other.docId)
                    && Objects.equals(sessionId, other.sessionId)
                    && Objects.equals(embeddingModelId, other.embeddingModelId)
                    && Objects.equals(fileName, other.fileName)
                    && Objects.equals(fileType, other.fileType)
                    && Arrays.equals(bytes, other.bytes)
                    && chunkStrategy == other.chunkStrategy
                    && Objects.equals(chunkDelimiter, other.chunkDelimiter)
                    && Objects.equals(ingestionConfig, other.ingestionConfig);
        }

        @Override
        public int hashCode() {
            int result = Objects.hash(tenantId, ownerOrgId, kbId, docId, sessionId, embeddingModelId,
                    fileName, fileType, chunkStrategy, chunkDelimiter, chunkSize, chunkOverlap, ingestionConfig);
            return 31 * result + Arrays.hashCode(bytes);
        }

        @Override
        public String toString() {
            return "IngestCommand[tenantId=" + tenantId
                    + ", kbId=" + kbId
                    + ", docId=" + docId
                    + ", fileName=" + fileName
                    + ", fileType=" + fileType
                    + ", bytesLength=" + (bytes != null ? bytes.length : 0)
                    + ", chunkStrategy=" + chunkStrategy
                    + ", chunkSize=" + chunkSize
                    + ", chunkOverlap=" + chunkOverlap + "]";
        }
    }

    /**
     * 离线文档摄取执行结果摘要。
     *
     * @param parserCode      实际生效的解析器编码
     * @param totalPages      解析页数
     * @param chunkCount      可检索切片总数（不含纯承载的 PARENT 行）
     * @param embeddedCount   成功完成向量化的切片数
     * @param embeddingDim    探测到的向量维度（可为空）
     * @param elapsedMs       摄取总耗时（毫秒）
     */
    public record IngestResult(
            String parserCode,
            int totalPages,
            int chunkCount,
            int embeddedCount,
            Integer embeddingDim,
            long elapsedMs
    ) {}

    private final List<DocumentParser> parsers;
    private final List<ChunkingStrategy> chunkers;
    private final List<ChunkEnricher> enrichers;
    private final TextTokenizer tokenizer;
    private final EmbeddingClient embeddingClient;
    private final DocumentChunkMapper chunkMapper;
    private final ObjectMapper objectMapper;

    /**
     * 构造离线文档摄取管线编排器。
     */
    public IngestionPipeline(List<DocumentParser> parsers,
                             List<ChunkingStrategy> chunkers,
                             List<ChunkEnricher> enrichers,
                             TextTokenizer tokenizer,
                             EmbeddingClient embeddingClient,
                             DocumentChunkMapper chunkMapper,
                             ObjectMapper objectMapper) {
        this.parsers = parsers.stream().sorted(Comparator.comparingInt(DocumentParser::order)).toList();
        this.chunkers = List.copyOf(chunkers);
        this.enrichers = enrichers.stream().sorted(Comparator.comparingInt(ChunkEnricher::order)).toList();
        this.tokenizer = tokenizer;
        this.embeddingClient = embeddingClient;
        this.chunkMapper = chunkMapper;
        this.objectMapper = objectMapper;
    }

    /**
     * 执行完整的结构化解析、切片、增强、多语言分词、批量向量化与落库流程。
     *
     * @param cmd 摄取命令参数
     * @return 摄取摘要结果
     * @throws IOException 解析文件字节失败时抛出
     */
    public IngestResult execute(IngestCommand cmd) throws IOException {
        return persist(prepare(cmd));
    }

    /**
     * 执行文档解析、切块、上下文增强与批量向量计算（不写入数据库），用于在锁外完成耗时计算。
     *
     * @param cmd 摄取命令
     * @return 待落库的切片计算结果
     * @throws IOException 解析文件字节失败时抛出
     */
    public PreparedIngestion prepare(IngestCommand cmd) throws IOException {
        long startMs = System.currentTimeMillis();
        KbIngestionConfig ingCfg = cmd.ingestionConfig() != null ? cmd.ingestionConfig() : KbIngestionConfig.defaults();

        // 1. 路由解析器生成结构化 Document IR
        DocumentParser parser = resolveParser(cmd.fileType(), ingCfg.resolvedParseMode());
        ParsedDocument document = parser.parse(new DocumentParser.ParseInput(
                cmd.fileName(), cmd.fileType(), cmd.bytes(), ingCfg, cmd.tenantId()
        ));

        // 2. 路由切片策略产出切片草稿
        ChunkStrategy strategy = cmd.chunkStrategy() != null ? cmd.chunkStrategy() : ChunkStrategy.RECURSIVE;
        ChunkingStrategy chunker = resolveChunker(strategy);
        List<ChunkDraft> drafts = chunker.chunk(document, new ChunkingStrategy.ChunkOptions(
                strategy, cmd.chunkSize(), cmd.chunkOverlap(), cmd.chunkDelimiter(), ingCfg
        ));

        // 3. 链式执行上下文增强器
        for (ChunkEnricher enricher : enrichers) {
            drafts = enricher.enrich(document, drafts, ingCfg);
        }

        return prepareFromDrafts(cmd, parser, document, strategy, drafts, startMs);
    }

    /**
     * 将已准备好的切片批量写入数据库（建议在持有文档排他锁的短事务内调用，防止删除文档后残留孤立切片）。
     *
     * @param prepared 预计算切片结果
     * @return 摄取统计结果
     */
    public IngestResult persist(PreparedIngestion prepared) {
        for (DocumentChunkMapper.ChunkInsertParam param : prepared.insertParams()) {
            chunkMapper.insertChunk(param);
        }
        long elapsedMs = System.currentTimeMillis() - prepared.startMs();
        log.info("文档摄取管线完成: file='{}', parser={}, strategy={}, chunks={}, parents={}, embedded={}, dim={}, elapsed={}ms",
                prepared.fileName(), prepared.parserCode(), prepared.strategyName(), prepared.chunkCount(),
                prepared.parentCount(), prepared.embeddedCount(), prepared.embeddingDim(), elapsedMs);
        return new IngestResult(
                prepared.parserCode(), prepared.totalPages(), prepared.chunkCount(),
                prepared.embeddedCount(), prepared.embeddingDim(), elapsedMs
        );
    }

    /** 预计算完成的待落库切片封装。 */
    public record PreparedIngestion(
            String fileName,
            String parserCode,
            String strategyName,
            int totalPages,
            int parentCount,
            int chunkCount,
            int embeddedCount,
            Integer embeddingDim,
            long startMs,
            List<DocumentChunkMapper.ChunkInsertParam> insertParams
    ) {}

    /**
     * 将增强后的切片草稿拆分为父块与可检索子块/普通块，完成批量向量化并构建待落库参数列表。
     *
     * @param cmd      摄取命令上下文
     * @param parser   实际执行的文档解析器
     * @param document 结构化解析文档 IR
     * @param strategy 切片策略
     * @param drafts   增强后的切片草稿列表
     * @param startMs  摄取开始时间戳（毫秒）
     * @return 预计算完成的待落库切片封装
     */
    private PreparedIngestion prepareFromDrafts(
            IngestCommand cmd,
            DocumentParser parser,
            ParsedDocument document,
            ChunkStrategy strategy,
            List<ChunkDraft> drafts,
            long startMs
    ) {
        // 拆分父块与可检索块：父块仅作为上下文回溯容器不参与向量化，子块/普通块参与批量向量化建索
        List<ChunkDraft> parentDrafts = new ArrayList<>();
        List<ChunkDraft> searchableDrafts = new ArrayList<>();
        for (ChunkDraft draft : drafts) {
            if (draft.chunkType() == ChunkType.PARENT) {
                parentDrafts.add(draft);
            } else {
                searchableDrafts.add(draft);
            }
        }

        // 先为父块预分配 UUIDv7 并建立本地索引映射，供子块通过 parentLocalIndex 关联父块 ID
        List<DocumentChunkMapper.ChunkInsertParam> insertParams = new ArrayList<>(parentDrafts.size() + searchableDrafts.size());
        Map<Integer, UUID> parentIdMap = new HashMap<>();
        for (ChunkDraft parent : parentDrafts) {
            UUID parentId = UuidV7Util.nextId();
            if (parent.parentLocalIndex() != null) {
                parentIdMap.put(parent.parentLocalIndex(), parentId);
            }
            String metaJson = sanitizeStorageText(serializeMetadata(parent.metadata()));
            insertParams.add(new DocumentChunkMapper.ChunkInsertParam(
                    parentId, cmd.tenantId(), cmd.ownerOrgId(), cmd.kbId(), cmd.docId(), cmd.sessionId(),
                    null, ChunkType.PARENT.name(), parent.chunkIndex(),
                    sanitizeStorageText(parent.content()), sanitizeStorageText(parent.effectiveIndexContent()), "", metaJson,
                    null, null, null, parent.tokenCount()
            ));
        }

        List<String> embedInputs = searchableDrafts.stream()
                .map(draft -> sanitizeStorageText(draft.effectiveIndexContent()))
                .toList();
        EmbeddingClient.BatchEmbeddingResult embedResult = embeddingClient.embedBatchWithDimension(
                embedInputs, cmd.embeddingModelId(), cmd.tenantId());
        List<String> vectors = embedResult.vectors();
        Integer detectedDim = embedResult.dimension();

        int embeddedCount = 0;
        for (int i = 0; i < searchableDrafts.size(); i++) {
            ChunkDraft draft = searchableDrafts.get(i);
            String vecLiteral = i < vectors.size() ? vectors.get(i) : null;
            if (vecLiteral != null) {
                embeddedCount++;
            }
            UUID parentChunkId = draft.parentLocalIndex() != null ? parentIdMap.get(draft.parentLocalIndex()) : null;
            String safeContent = sanitizeStorageText(draft.content());
            String safeIndexContent = sanitizeStorageText(draft.effectiveIndexContent());
            String tokenized = sanitizeStorageText(tokenizer.toTsVectorInput(safeIndexContent));
            String metaJson = sanitizeStorageText(serializeMetadata(draft.metadata()));
            insertParams.add(new DocumentChunkMapper.ChunkInsertParam(
                    UuidV7Util.nextId(), cmd.tenantId(), cmd.ownerOrgId(), cmd.kbId(), cmd.docId(), cmd.sessionId(),
                    parentChunkId, draft.chunkType().name(), draft.chunkIndex(),
                    safeContent, safeIndexContent, tokenized, metaJson,
                    vecLiteral, vecLiteral != null ? detectedDim : null,
                    vecLiteral != null ? cmd.embeddingModelId() : null, draft.tokenCount()
            ));
        }

        return new PreparedIngestion(
                cmd.fileName(), parser.code(), strategy.name(), document.totalPages(),
                parentDrafts.size(), searchableDrafts.size(), embeddedCount, detectedDim,
                startMs, insertParams
        );
    }

    /**
     * 按解析模式与优先级路由最匹配的文档解析器（优先高精度，未注册时安全回退本地解析器）。
     *
     * @param fileType 文件扩展名（小写）
     * @param mode     目标解析模式
     * @return 匹配的文档解析器
     */
    private DocumentParser resolveParser(String fileType, ParseMode mode) {
        for (DocumentParser parser : parsers) {
            if (parser.supports(fileType, mode)) {
                return parser;
            }
        }
        for (DocumentParser parser : parsers) {
            if (parser.supports(fileType, ParseMode.STANDARD)) {
                return parser;
            }
        }
        return parsers.getFirst();
    }

    /**
     * 按目标切块策略路由匹配的切片器。
     *
     * @param strategy 目标切块策略
     * @return 匹配的切片策略实现
     */
    private ChunkingStrategy resolveChunker(ChunkStrategy strategy) {
        for (ChunkingStrategy chunker : chunkers) {
            if (chunker.supports(strategy)) {
                return chunker;
            }
        }
        return chunkers.getFirst();
    }

    /**
     * 安全序列化切片元数据为 JSON 字符串。
     *
     * @param metadata 切片元数据映射
     * @return 序列化后的 JSON 字符串，失败或为空时返回 {@code "{}"}
     */
    private String serializeMetadata(Map<String, Object> metadata) {
        if (metadata == null || metadata.isEmpty()) {
            return "{}";
        }
        try {
            return objectMapper.writeValueAsString(metadata);
        } catch (Exception ex) {
            log.warn("序列化切片元数据失败，将降级为空对象: reason={}", ex.getMessage());
            return "{}";
        }
    }

    /**
     * 兜底剥离数据库 UTF-8 文本字段禁用的 NUL（0x00）字节，防止第三方解析器产出的脏字符导致落库失败。
     *
     * @param text 原始待落库文本
     * @return 剔除 NUL 字符后的安全文本
     */
    private String sanitizeStorageText(String text) {
        if (text == null || text.isEmpty()) {
            return text != null ? text : "";
        }
        return text.indexOf('\0') >= 0 ? text.replace("\u0000", "") : text;
    }
}
