package com.cudx.cloud.file.dto;

import lombok.Data;

/**
 * 中转文件上传附加参数对象。
 */
@Data
public class FileUploadCommand {

    /**
     * 业务分类标识（如 {@code GENERAL}、{@code AVATAR}、{@code KB_DOC}、{@code CHAT_ATTACHMENT}、{@code AUDIT_ARCHIVE}）。
     */
    private String bizType;

    /**
     * 关联业务单据 ID（可选）。
     */
    private String bizId;

    /**
     * 访问级别（{@code PRIVATE} 私有鉴权访问 / {@code PUBLIC} 公开免登录预览），默认 {@code PRIVATE}。
     */
    private String accessLevel;

    /**
     * 文件备注说明（可选）。
     */
    private String remark;
}
