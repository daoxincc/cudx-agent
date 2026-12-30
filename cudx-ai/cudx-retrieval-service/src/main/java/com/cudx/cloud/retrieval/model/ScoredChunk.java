package com.cudx.cloud.retrieval.model;

import com.cudx.cloud.retrieval.enums.ChunkStrategy;
import com.cudx.cloud.retrieval.enums.ChunkType;
import lombok.Data;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 多路召回、融合、精排与后处理阶段流转的统一候选切片对象。
 */
@Data
public class ScoredChunk {

    /** 切片 ID */
    private String chunkId;
    /** 所属文档 ID */
    private String docId;
    /** 原始文件名 */
    private String fileName;
    /** 切片顺序号 */
    private int chunkIndex;
    /** 切片存储类型（STANDARD / PARENT / CHILD） */
    private ChunkType chunkType = ChunkType.STANDARD;
    /** 兼容旧版的切片模式标识（STANDARD / PARENT_CHILD） */
    private String chunkMode = ChunkType.STANDARD.name();
    /** 父切片 ID（新表结构父子关联） */
    private String parentChunkId;
    /** 父切片序号（用于标题展示与同父去重） */
    private Integer parentIndex;
    /** 父切片完整正文 */
    private String parentContent;
    /** 当前切片展示原文 */
    private String content;
    /** 经过邻接窗口扩展或父块回溯后最终呈现给调用方的正文 */
    private String expandedContent;
    /** 来源页码（可为空） */
    private Integer pageNo;
    /** 章节标题路径（可为空） */
    private String headingPath;
    /** 语义向量相似度得分 */
    private double vectorScore;
    /** 多语言词法相关度得分 */
    private double keywordScore;
    /** 原始 RRF 累加得分 */
    private double rawRrfScore;
    /** 归一化后的 RRF 融合得分（0~1） */
    private double normalizedRrf;
    /** 精排模型相关度得分（未启用精排时为空） */
    private Double rerankScore;
    /** 最终综合排序得分（0~1） */
    private double finalScore;
    /** 是否应用了邻接窗口扩展 */
    private boolean adjacentExpanded;
    /** 扩展元数据 */
    private Map<String, Object> metadata = new LinkedHashMap<>();

    /**
     * 获取对最终回答/精排生效的完整正文内容（优先邻接扩展内容，其次父块正文，最后当前切片原文）。
     *
     * @return 生效的完整正文内容
     */
    public String effectiveContent() {
        if (expandedContent != null && !expandedContent.isBlank()) {
            return expandedContent;
        }
        if ((chunkType == ChunkType.CHILD || ChunkStrategy.PARENT_CHILD.name().equals(chunkMode))
                && parentContent != null && !parentContent.isBlank()) {
            return parentContent;
        }
        return content != null ? content : "";
    }

    /**
     * 判断当前候选切片是否为父子回溯模式。
     *
     * @return 若为父子分块则返回 {@code true}
     */
    public boolean isParentChild() {
        return chunkType == ChunkType.CHILD || ChunkStrategy.PARENT_CHILD.name().equals(chunkMode);
    }
}
