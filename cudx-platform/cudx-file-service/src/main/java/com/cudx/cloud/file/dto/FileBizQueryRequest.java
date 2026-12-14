package com.cudx.cloud.file.dto;

/**
 * 按单个业务单据查询关联文件的参数对象。
 *
 * @param tenantId 租户标识（为空默认 {@code default}）
 * @param bizType  业务类型编码（必填）
 * @param bizId    业务单据 ID（必填）
 * @param bizField 业务字段槽位（可选；为空时返回该单据下所有槽位关联的文件）
 */
public record FileBizQueryRequest(
        String tenantId,
        String bizType,
        String bizId,
        String bizField
) {
}
