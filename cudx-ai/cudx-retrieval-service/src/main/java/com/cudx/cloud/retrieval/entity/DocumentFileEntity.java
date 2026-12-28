package com.cudx.cloud.retrieval.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 上传文档原件实体类，对应表 {@code retrieval.document_file}。
 */
@Data
@TableName("retrieval.document_file")
public class DocumentFileEntity {

    /** 文档主键 ID */
    @TableId(type = IdType.INPUT)
    private UUID id;
    /** 租户标识 */
    private String tenantId;
    /** 归属组织 ID */
    private UUID orgId;
    /** 上传人用户 ID */
    private String userId;
    /** 所属知识库 ID（临时会话附件可为空） */
    private UUID kbId;
    /** 关联会话 ID（全局知识库文档可为空） */
    private UUID sessionId;
    /** 原始文件名 */
    private String fileName;
    /** 文件扩展类型 */
    private String fileType;
    /** 文件大小（字节） */
    private Long fileSize;
    /** 关联文件存储服务对象 ID */
    private UUID fileObjectId;
    /** 存储路径 */
    private String storagePath;
    /** 内容 SHA-256 摘要 */
    private String contentHash;
    /** 解析状态（PENDING / PARSING / READY / FAILED） */
    private String parseStatus;
    /** 切片总数 */
    private Integer chunkCount;
    /** 失败原因 */
    private String errorMessage;
    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
    /** 更新时间 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
