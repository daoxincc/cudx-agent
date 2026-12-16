package com.cudx.cloud.system.dto;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 字典类型管理视图对象（包含当前子项数量，便于前端展示与级联删除提示）。
 */
public record DictTypeVO(
        UUID id,
        String tenantId,
        String dictCode,
        String dictName,
        String status,
        boolean systemBuiltIn,
        long itemCount,
        String remark,
        String createdBy,
        OffsetDateTime createdAt,
        String updatedBy,
        OffsetDateTime updatedAt
) {
}
