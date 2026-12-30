package com.cudx.cloud.file.entity;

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
 * 文件与业务单据多对多关联实体类，对应表 {@code file_storage.file_biz_relation}。
 */
@Data
@TableName("file_storage.file_biz_relation")
public class FileBizRelationEntity {

    /** 主键 ID（UUIDv7） */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 租户 ID */
    private String tenantId;

    /** 关联文件对象 ID */
    private UUID fileId;

    /** 关联业务类型 */
    private String bizType;

    /** 关联业务单据 ID */
    private String bizId;

    /** 业务表单字段标识 */
    private String bizField;

    /** 附件展示排序号 */
    private Integer sortOrder;

    /** 创建人 */
    @TableField(fill = FieldFill.INSERT)
    private String createdBy;

    /** 创建时间 */
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
