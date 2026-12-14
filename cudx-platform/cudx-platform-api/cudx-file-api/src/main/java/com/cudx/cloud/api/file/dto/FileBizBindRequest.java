package com.cudx.cloud.api.file.dto;

import java.util.List;
import java.util.UUID;

/**
 * 业务单据与文件绑定/全量替换请求参数（供微服务内部调用）。
 *
 * @param tenantId   租户标识（为空默认 {@code default}）
 * @param bizType    业务类型编码（如 {@code CONTRACT}、{@code USER_AVATAR}）
 * @param bizId      业务单据 ID
 * @param bizField   业务字段槽位（为空默认 {@code DEFAULT}，用于区分同一单据下不同附件区）
 * @param fileIds    待绑定的文件主键 ID 列表（按列表顺序写入 {@code sort_order}）
 * @param operatorId 操作人 ID（可选）
 */
public record FileBizBindRequest(
        String tenantId,
        String bizType,
        String bizId,
        String bizField,
        List<UUID> fileIds,
        String operatorId
) {
}
