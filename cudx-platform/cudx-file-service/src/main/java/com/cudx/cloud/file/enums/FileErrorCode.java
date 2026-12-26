package com.cudx.cloud.file.enums;

import com.cudx.cloud.common.exception.ErrorCode;

/**
 * 文件与对象存储服务业务错误码枚举（对应 {@code cudx-file-service/src/main/resources/i18n/messages_*.properties}）。
 */
public enum FileErrorCode implements ErrorCode {

    FILE_EMPTY(400, "file.upload.empty", "上传文件不能为空"),
    ORIGINAL_NAME_REQUIRED(400, "file.upload.original_name_required", "原始文件名不能为空"),
    UPLOAD_FAILED(500, "file.upload.failed", "文件上传失败: {0}"),
    PRESIGN_UPLOAD_FAILED(500, "file.upload.presign_failed", "生成预签名上传地址失败: {0}"),
    UPLOAD_NOT_FOUND_IN_STORAGE(400, "file.upload.not_found_in_storage", "未检测到已上传的文件，请先完成上传后再确认"),
    PRESIGN_DOWNLOAD_FAILED(500, "file.download.presign_failed", "生成预签名下载链接失败: {0}"),
    READ_BYTES_FAILED(500, "file.download.read_bytes_failed", "读取文件字节流失败: {0}"),
    READ_STORAGE_FAILED(500, "file.download.read_storage_failed", "读取文件失败: {0}"),
    SHARE_SERVICE_UNAVAILABLE(503, "file.share.service_unavailable", "临时分享服务暂不可用，请稍后重试"),
    SHARE_LINK_INVALID(404, "file.share.link_invalid", "分享链接无效或已过期"),
    SHARE_LINK_NOT_FOUND(404, "file.share.link_not_found", "分享链接不存在或已过期"),
    FILE_NOT_FOUND_OR_DELETED(404, "file.object.not_found_or_deleted", "文件不存在或已被删除"),
    FILE_ID_REQUIRED(400, "file.object.id_required", "文件 ID 不能为空"),
    PUBLIC_FILE_NOT_FOUND(404, "file.object.public_not_found", "公开文件不存在或无访问权限"),
    FILE_NOT_FOUND_OR_NO_ACCESS(404, "file.object.not_found_or_no_access", "文件不存在或无权访问"),
    FILE_NOT_READY(400, "file.object.not_ready", "文件尚未完成上传确认，暂不可访问"),
    FILE_SIZE_EXCEEDED(400, "file.validation.size_exceeded", "文件大小超过系统限制（最大 {0} MB）"),
    FILE_TYPE_NOT_SUPPORTED(400, "file.validation.type_not_supported", "不支持的文件类型: .{0}"),
    ACCESS_LEVEL_NOT_SUPPORTED(400, "file.validation.access_level_not_supported", "不支持的访问级别，仅支持 PUBLIC 或 PRIVATE"),
    STORAGE_BUCKET_NOT_FOUND(500, "file.storage.bucket_not_found", "存储桶不存在: {0}"),
    STORAGE_CONNECT_FAILED(500, "file.storage.connect_failed", "连接文件存储服务失败: {0}"),
    BIND_FILE_NOT_FOUND(404, "file.relation.file_not_found", "待绑定的文件不存在或已删除: {0}"),
    BIZ_TYPE_REQUIRED(400, "file.relation.biz_type_required", "业务类型 bizType 不能为空"),
    BIZ_ID_REQUIRED(400, "file.relation.biz_id_required", "业务单据 ID bizId 不能为空");

    private final int code;
    private final String messageCode;
    private final String defaultMessage;

    FileErrorCode(int code, String messageCode, String defaultMessage) {
        this.code = code;
        this.messageCode = messageCode;
        this.defaultMessage = defaultMessage;
    }

    @Override
    public int code() {
        return code;
    }

    @Override
    public String messageCode() {
        return messageCode;
    }

    @Override
    public String defaultMessage() {
        return defaultMessage;
    }
}
