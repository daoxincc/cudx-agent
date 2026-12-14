package com.cudx.cloud.api.file.dto;

import java.util.List;

/**
 * 按多个业务单据 ID 批量查询关联文件的参数对象（避免业务列表页 N+1 跨服务调用）。
 *
 * @param tenantId 租户标识（为空默认 {@code default}）
 * @param bizType  业务类型编码（必填）
 * @param bizIds   业务单据 ID 列表（必填）
 * @param bizField 业务字段槽位（可选）
 */
public record FileBizBatchQueryRequest(
        String tenantId,
        String bizType,
        List<String> bizIds,
        String bizField
) {
}
