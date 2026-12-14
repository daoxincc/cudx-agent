package com.cudx.cloud.api.file.dto;

import java.util.List;
import java.util.UUID;

/**
 * 业务单据与文件解绑请求参数（支持按文件集合、按字段槽位、或按整条单据解绑）。
 *
 * @param tenantId 租户标识（为空默认 {@code default}）
 * @param bizType  业务类型编码（必填）
 * @param bizId    业务单据 ID（必填）
 * @param bizField 业务字段槽位（可选；为空且 {@code fileIds} 为空时解绑整条单据的全部关联）
 * @param fileIds  待解绑的指定文件 ID 列表（可选）
 */
public record FileBizUnbindRequest(
        String tenantId,
        String bizType,
        String bizId,
        String bizField,
        List<UUID> fileIds
) {
}
