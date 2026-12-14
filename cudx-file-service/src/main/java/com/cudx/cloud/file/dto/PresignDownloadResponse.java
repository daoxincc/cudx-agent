package com.cudx.cloud.file.dto;

import java.util.UUID;

/**
 * 预签名下载/预览链接响应体。
 *
 * @param fileId        文件 ID
 * @param originalName  原始文件名
 * @param downloadUrl   MinIO 临时 GET 预签名地址
 * @param expirySeconds 链接有效时长（秒）
 */
public record PresignDownloadResponse(
        UUID fileId,
        String originalName,
        String downloadUrl,
        int expirySeconds
) {
}
