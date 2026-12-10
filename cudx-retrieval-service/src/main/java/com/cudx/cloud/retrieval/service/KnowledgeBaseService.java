package com.cudx.cloud.retrieval.service;

import com.cudx.cloud.common.dto.CitationItem;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 私有化知识库与 Hybrid RAG 检索服务接口。
 */
public interface KnowledgeBaseService {

    List<Map<String, Object>> listKnowledgeBases();

    UUID createKnowledgeBase(String name, String description, String chunkStrategy,
                             String chunkDelimiter, Integer chunkSize, Integer chunkOverlap);

    void updateKnowledgeBaseConfig(UUID kbId, String chunkStrategy, String chunkDelimiter,
                                   Integer chunkSize, Integer chunkOverlap);

    void deleteKnowledgeBase(UUID kbId);

    List<Map<String, Object>> listDocuments(UUID kbId);

    List<Map<String, Object>> listChunks(UUID docId);

    void deleteDocument(UUID docId);

    Map<String, Object> uploadAndIndexDocument(MultipartFile file, UUID kbId, UUID sessionId,
                                               String overrideStrategy, Integer overrideChunkSize,
                                               Integer overrideChunkOverlap, String overrideDelimiter);

    List<CitationItem> hybridSearch(String query, List<UUID> kbIds, List<UUID> docIds,
                                    UUID sessionId, int topK, boolean enableRerank, String rerankUrl);

    Map<String, Object> hybridSearchDetailed(String query, List<UUID> kbIds, List<UUID> docIds,
                                             UUID sessionId, int topK, boolean enableRerank, String rerankUrl);
}
