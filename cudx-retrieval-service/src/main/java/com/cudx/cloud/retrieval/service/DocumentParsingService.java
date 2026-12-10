package com.cudx.cloud.retrieval.service;

import java.io.IOException;
import java.util.List;

/**
 * 文档解析与多策略切块服务接口。
 */
public interface DocumentParsingService {

    record ParentChildChunk(int parentIndex, String parentContent, String childContent) {}

    String extractText(String fileName, byte[] bytes) throws IOException;

    List<String> chunkText(String text, String strategy, int chunkSize, int chunkOverlap, String customDelimiter);

    List<ParentChildChunk> chunkParentChild(String text, int chunkSize, int chunkOverlap);

    List<String> chunkText(String text, int chunkSize, int chunkOverlap);
}
