package com.cudx.cloud.file.enums;

/**
 * 对象存储文件上传状态枚举。
 */
public enum FileUploadStatus {

    /** 已签发预签名 URL，等待客户端直传确认。 */
    UPLOADING,

    /** 已完成上传并确认落盘就绪。 */
    READY
}
