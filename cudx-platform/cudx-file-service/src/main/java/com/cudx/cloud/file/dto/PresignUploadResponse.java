package com.cudx.cloud.file.dto;

import com.cudx.cloud.api.file.dto.FileObjectVO;

import java.util.UUID;

/**
 * 预签名直传申请响应体。
 *
 * @param fileId        文件记录 ID（直传完成后需携带该 ID 调用确认接口）
 * @param bucketName    MinIO 存储桶名称
 * @param objectKey     MinIO 对象键路径
 * @param uploadUrl     MinIO PUT 预签名直传地址（若命中秒传则为空）
 * @param expirySeconds 预签名 URL 有效期（秒）
 * @param instantHit    是否命中同租户 SHA-256 秒传（命中时无需再向 MinIO 上传）
 * @param file          命中秒传时直接返回的可用文件元数据
 */
public record PresignUploadResponse(
        UUID fileId,
        String bucketName,
        String objectKey,
        String uploadUrl,
        int expirySeconds,
        boolean instantHit,
        FileObjectVO file
) {
}
