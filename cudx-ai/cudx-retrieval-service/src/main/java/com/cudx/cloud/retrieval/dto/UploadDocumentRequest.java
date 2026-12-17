package com.cudx.cloud.retrieval.dto;

import lombok.Data;

import java.util.UUID;

/**
 * 文档上传与切片覆盖参数对象。
 */
@Data
public class UploadDocumentRequest {

    /** 目标知识库 ID（上传到知识库时传入） */
    private UUID kbId;
    /** 关联会话 ID（上传为会话临时附件时传入） */
    private UUID sessionId;
    /** 本次上传临时覆盖的切块策略（如 RECURSIVE / FIXED / DELIMITER） */
    private String chunkStrategy;
    /** 本次上传临时覆盖的切块目标字符长度 */
    private Integer chunkSize;
    /** 本次上传临时覆盖的相邻切块重叠字符长度 */
    private Integer chunkOverlap;
    /** 本次上传临时覆盖的自定义切块分隔符 */
    private String chunkDelimiter;
    /** 是否异步解析建索（默认知识库上传异步、会话临时附件同步） */
    private Boolean asyncParse;
    /** 关联文件存储服务对象 ID（可选） */
    private UUID fileObjectId;
}
