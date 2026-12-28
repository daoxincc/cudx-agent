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

    @TableId(type = IdType.INPUT)
    private UUID id;

    private String tenantId;
    private UUID fileId;
    private String bizType;
    private String bizId;
    private String bizField;
    private Integer sortOrder;
    @TableField(fill = FieldFill.INSERT)
    private String createdBy;
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
