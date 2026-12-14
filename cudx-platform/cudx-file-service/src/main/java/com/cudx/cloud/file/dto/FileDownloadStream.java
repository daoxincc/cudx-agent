package com.cudx.cloud.file.dto;

import java.io.InputStream;

/**
 * 服务端流式下载封装对象。
 *
 * @param inputStream  MinIO 对象输入流（调用方负责关闭）
 * @param originalName 原始文件名
 * @param contentType  MIME 类型
 * @param sizeBytes    文件字节大小
 */
public record FileDownloadStream(
        InputStream inputStream,
        String originalName,
        String contentType,
        long sizeBytes
) {
}
