package com.cudx.cloud.workflow.dto;

import java.time.OffsetDateTime;

/**
 * 发布流程新版本请求。
 *
 * @param expectedUpdatedAt 期望的草稿最后更新时间（用于防止并发保存后误发布他人草稿）
 */
public record PublishDefinitionRequest(
        OffsetDateTime expectedUpdatedAt
) {}
