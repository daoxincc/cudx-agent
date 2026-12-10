package com.cudx.cloud.retrieval.service;

import java.io.IOException;
import java.util.List;

/**
 * 文档解析与多策略切块服务接口。
 */
public interface DocumentParsingService {

    /**
     * 父子切片结构，用于小块索引检索、大块上下文召回。
     *
     * @param parentIndex   父切片序号
     * @param parentContent 父切片完整正文内容
     * @param childContent  子切片检索片段内容
     */
    record ParentChildChunk(int parentIndex, String parentContent, String childContent) {}

    /**
     * 文本切块请求参数。
     *
     * @param text            待切分的原始文本
     * @param strategy        切块策略（如 RECURSIVE / MARKDOWN / PARAGRAPH / FIXED）
     * @param chunkSize       目标切块字符数
     * @param chunkOverlap    相邻切块重叠字符数
     * @param customDelimiter 自定义分隔符（PARAGRAPH 策略下可选）
     */
    record ChunkRequest(
            String text,
            String strategy,
            int chunkSize,
            int chunkOverlap,
            String customDelimiter
    ) {}

    /**
     * 从上传文件字节流中提取纯文本内容（支持 PDF / Word / Markdown / TXT 等格式）。
     *
     * @param fileName 原始文件名（用于判断扩展名与 MIME 类型）
     * @param bytes    文件原始字节数组
     * @return 提取后的纯文本内容
     * @throws IOException 读取或解析文件失败时抛出
     */
    String extractText(String fileName, byte[] bytes) throws IOException;

    /**
     * 按指定的切块策略与参数将文本切分为片段列表。
     *
     * @param request 切块请求参数
     * @return 切分后的文本片段列表
     */
    List<String> chunkText(ChunkRequest request);

    /**
     * 执行父子切块（先切父块，再在父块内切分子块），提升 RAG 检索精度与上下文完整性。
     *
     * @param text         待切分的原始文本
     * @param chunkSize    父切片目标字符数
     * @param chunkOverlap 相邻切片重叠字符数
     * @return 父子切片列表
     */
    List<ParentChildChunk> chunkParentChild(String text, int chunkSize, int chunkOverlap);

    /**
     * 使用默认递归策略将文本切分为片段列表。
     *
     * @param text         待切分的原始文本
     * @param chunkSize    目标切块字符数
     * @param chunkOverlap 相邻切块重叠字符数
     * @return 切分后的文本片段列表
     */
    List<String> chunkText(String text, int chunkSize, int chunkOverlap);
}
