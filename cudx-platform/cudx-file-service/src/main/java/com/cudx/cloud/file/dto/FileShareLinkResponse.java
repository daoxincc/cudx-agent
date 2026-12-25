package com.cudx.cloud.file.dto;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 同源临时文件分享链接响应。
 *
 * @param fileId        文件主键 ID
 * @param originalName  原始文件名
 * @param shareUrl      同源相对分享路径（如 {@code /api/v1/files/share/<ticket>}）
 * @param expirySeconds 有效期（秒）
 * @param expiresAt     预计过期时间
 */
public record FileShareLinkResponse(
        UUID fileId,
        String originalName,
        String shareUrl,
        int expirySeconds,
        OffsetDateTime expiresAt
) {
}
