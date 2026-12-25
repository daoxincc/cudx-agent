package com.cudx.cloud.retrieval.service;

import com.cudx.cloud.api.retrieval.dto.CitationItem;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.retrieval.dto.DocumentPageQuery;
import com.cudx.cloud.retrieval.dto.UploadDocumentRequest;
import com.cudx.cloud.retrieval.model.KbIngestionConfig;
import com.cudx.cloud.retrieval.model.KbRetrievalConfig;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 私有化知识库与 Hybrid RAG 检索服务接口。
 */
public interface KnowledgeBaseService {

    /**
     * 创建知识库命令参数。
     *
     * @param name             知识库名称
     * @param description      知识库描述
     * @param embeddingModelId 绑定的向量模型 ID（可为空，为空时使用租户默认向量模型）
     * @param rerankModelId    绑定的精排模型 ID（可为空）
     * @param chunkStrategy    默认切块策略
     * @param chunkDelimiter   自定义切块分隔符
     * @param chunkSize        默认切块目标字符数
     * @param chunkOverlap     相邻切块重叠字符数
     * @param ingestionConfig  结构化摄取配置（可为空，默认自动填充）
     * @param retrievalConfig  结构化检索配置（可为空，默认自动填充）
     */
    record CreateKbCommand(
            String name,
            String description,
            UUID embeddingModelId,
            UUID rerankModelId,
            String chunkStrategy,
            String chunkDelimiter,
            Integer chunkSize,
            Integer chunkOverlap,
            KbIngestionConfig ingestionConfig,
            KbRetrievalConfig retrievalConfig
    ) {}

    /**
     * 更新知识库切块、模型及摄取/检索配置命令参数。
     *
     * @param embeddingModelId 绑定的向量模型 ID
     * @param rerankModelId    绑定的精排模型 ID
     * @param chunkStrategy    切块策略
     * @param chunkDelimiter   自定义切块分隔符
     * @param chunkSize        切块目标字符数
     * @param chunkOverlap     相邻切块重叠字符数
     * @param ingestionConfig  结构化摄取配置（可为空）
     * @param retrievalConfig  结构化检索配置（可为空）
     */
    record UpdateKbConfigCommand(
            UUID embeddingModelId,
            UUID rerankModelId,
            String chunkStrategy,
            String chunkDelimiter,
            Integer chunkSize,
            Integer chunkOverlap,
            KbIngestionConfig ingestionConfig,
            KbRetrievalConfig retrievalConfig
    ) {}

    /**
     * 本地文档 Hybrid RAG 混合检索查询参数。
     *
     * @param query             用户检索问句或关键词
     * @param kbIds             限定的知识库 ID 列表
     * @param docIds            限定的文档 ID 列表
     * @param sessionId         关联的会话 ID
     * @param topK              返回的最大结果条数
     * @param enableRerank      是否启用精排（为空时自动沿用知识库默认配置）
     * @param rerankUrl         可选的临时覆盖精排服务地址
     * @param vectorWeight      可选覆盖的语义向量权重（0~1）
     * @param keywordWeight     可选覆盖的多语言词法权重（0~1）
     * @param minScoreThreshold 可选覆盖的最低相关性得分阈值（0~1）
     * @param adjacentWindow    可选覆盖的邻接窗口扩展半径（0~2）
     */
    record HybridSearchQuery(
            String query,
            List<UUID> kbIds,
            List<UUID> docIds,
            UUID sessionId,
            int topK,
            Boolean enableRerank,
            String rerankUrl,
            Double vectorWeight,
            Double keywordWeight,
            Double minScoreThreshold,
            Integer adjacentWindow
    ) {}

    /**
     * 查询所有知识库列表及其文档/切片统计信息。
     *
     * @return 知识库信息列表
     */
    List<Map<String, Object>> listKnowledgeBases();

    /**
     * 创建新的知识库。
     *
     * @param cmd 创建知识库命令参数
     * @return 新建知识库的 ID
     */
    UUID createKnowledgeBase(CreateKbCommand cmd);

    /**
     * 更新指定知识库的默认切块策略、模型与检索配置。
     *
     * @param kbId 知识库 ID
     * @param cmd  更新配置命令参数
     */
    void updateKnowledgeBaseConfig(UUID kbId, UpdateKbConfigCommand cmd);

    /**
     * 删除指定知识库及其下所有文档和切片。
     *
     * @param kbId 知识库 ID
     */
    void deleteKnowledgeBase(UUID kbId);

    /**
     * 查询指定知识库下的全部文档列表。
     *
     * @param kbId 知识库 ID
     * @return 文档信息列表
     */
    List<Map<String, Object>> listDocuments(UUID kbId);

    /**
     * 分页查询指定知识库下的文档清单（支持文件名、解析状态与文件类型筛选）。
     *
     * @param kbId  知识库 ID
     * @param query 分页与筛选查询参数
     * @return 文档分页结果
     */
    PageResult<Map<String, Object>> pageDocuments(UUID kbId, DocumentPageQuery query);

    /**
     * 查询指定文档解析生成的全部切片列表。
     *
     * @param docId 文档 ID
     * @return 切片详情列表
     */
    List<Map<String, Object>> listChunks(UUID docId);

    /**
     * 删除指定文档及其所有切片数据。
     *
     * @param docId 文档 ID
     */
    void deleteDocument(UUID docId);

    /**
     * 上传文档并执行结构化解析、切片、上下文增强、多语言分词与向量化建索。
     *
     * @param file 上传的文件对象
     * @param req  上传归属与切块覆盖参数
     * @return 入库结果摘要（含文档 ID、切片数量、耗时等）
     */
    Map<String, Object> uploadAndIndexDocument(MultipartFile file, UploadDocumentRequest req);

    /**
     * 基于统一文件服务已上传的 {@code fileObjectId} 拉取原文件并触发解析建索（前端单次上传闭环）。
     *
     * @param req 包含 {@code fileObjectId} 与知识库/切块覆盖参数
     * @return 入库结果摘要（含文档 ID、切片数量、耗时等）
     */
    Map<String, Object> ingestFromFileObject(UploadDocumentRequest req);

    /**
     * 执行本地文档 Hybrid RAG 混合检索（返回标准引用条目列表）。
     *
     * @param query 混合检索查询参数
     * @return 命中的引用条目列表
     */
    List<CitationItem> hybridSearch(HybridSearchQuery query);

    /**
     * 执行带详细各路得分、精排得分与分阶段耗时的 Hybrid RAG 调试检索。
     *
     * @param query 混合检索查询参数
     * @return 包含调试指标与命中片段的详细响应 Map
     */
    Map<String, Object> hybridSearchDetailed(HybridSearchQuery query);
}
