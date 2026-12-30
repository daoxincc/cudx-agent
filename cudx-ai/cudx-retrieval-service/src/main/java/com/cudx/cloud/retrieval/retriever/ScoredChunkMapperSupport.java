package com.cudx.cloud.retrieval.retriever;

import com.cudx.cloud.retrieval.enums.ChunkType;
import com.cudx.cloud.retrieval.model.ScoredChunk;

import java.util.Map;

/**
 * 检索查询结果行到 {@link ScoredChunk} 领域对象的映射辅助工具。
 */
final class ScoredChunkMapperSupport {

    /** 禁止外部实例化映射工具类。 */
    private ScoredChunkMapperSupport() {
    }

    /**
     * 将数据库查询行映射为 {@link ScoredChunk} 对象。
     *
     * @param row 数据库查询行 Map
     * @return 候选切片对象
     */
    static ScoredChunk fromRow(Map<String, Object> row) {
        ScoredChunk chunk = new ScoredChunk();
        chunk.setChunkId(asString(row.get("chunk_id")));
        chunk.setDocId(asString(row.get("doc_id")));
        chunk.setFileName(asString(row.get("file_name")));
        chunk.setChunkIndex(row.get("chunk_index") instanceof Number n ? n.intValue() : 0);
        chunk.setContent(asString(row.get("content")));
        chunk.setChunkType(ChunkType.parseOrDefault(asString(row.get("chunk_type"))));
        String mode = asString(row.get("chunk_mode"));
        chunk.setChunkMode(mode != null && !mode.isBlank() ? mode : ChunkType.STANDARD.name());
        chunk.setParentChunkId(asString(row.get("parent_chunk_id")));
        chunk.setParentIndex(row.get("parent_index") instanceof Number n ? n.intValue() : null);
        chunk.setParentContent(asString(row.get("parent_content")));
        chunk.setHeadingPath(asString(row.get("heading_path")));
        chunk.setPageNo(row.get("page_no") instanceof Number n ? n.intValue() : null);
        return chunk;
    }

    /**
     * 安全转换可空对象为字符串。
     *
     * @param value 待转换对象
     * @return 字符串值，入参为 {@code null} 时返回 {@code null}
     */
    private static String asString(Object value) {
        return value != null ? String.valueOf(value) : null;
    }
}
