package com.cudx.cloud.api.file.dto;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 文件与业务单据关联视图对象（聚合关联元信息与完整文件元数据）。
 *
 * @param relationId 关联记录主键 ID
 * @param bizType    业务类型编码
 * @param bizId      业务单据 ID
 * @param bizField   业务字段槽位
 * @param sortOrder  展示排序号
 * @param createdBy  绑定操作人 ID
 * @param createdAt  绑定时间
 * @param file       关联的文件对象元数据
 */
public record FileBizRelationVO(
        UUID relationId,
        String bizType,
        String bizId,
        String bizField,
        int sortOrder,
        String createdBy,
        OffsetDateTime createdAt,
        FileObjectVO file
) {
}
