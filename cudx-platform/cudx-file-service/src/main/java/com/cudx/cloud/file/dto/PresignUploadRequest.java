package com.cudx.cloud.file.dto;

/**
 * 预签名直传申请请求体（用于大文件由前端直接 PUT 上传至 MinIO）。
 *
 * @param originalName 原始文件名（必填）
 * @param contentType  文件 MIME 类型（可选，默认 {@code application/octet-stream}）
 * @param sizeBytes    预期文件字节数（可选，用于提前校验体积上限）
 * @param bizType      业务分类（可选，默认 {@code GENERAL}）
 * @param bizId        关联业务单据 ID（可选）
 * @param accessLevel  访问级别（{@code PRIVATE} / {@code PUBLIC}，默认 {@code PRIVATE}）
 * @param sha256       文件内容 SHA-256（可选，传入时支持同租户秒传复用）
 * @param remark       备注说明（可选）
 */
public record PresignUploadRequest(
        String originalName,
        String contentType,
        Long sizeBytes,
        String bizType,
        String bizId,
        String accessLevel,
        String sha256,
        String remark
) {
}
