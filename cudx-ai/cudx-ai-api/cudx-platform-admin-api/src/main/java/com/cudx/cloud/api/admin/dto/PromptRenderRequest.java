package com.cudx.cloud.api.admin.dto;

import java.util.Map;
import java.util.UUID;

/**
 * 内部微服务渲染 Prompt 模板的统一请求体。
 *
 * @param tenantId   租户标识
 * @param promptCode 模板编码（当 {@code versionId} 为空时按租户 + 编码取当前线上发布版本）
 * @param versionId  指定 Prompt 版本 ID（优先于 {@code promptCode}）
 * @param variables  占位符变量键值映射（可为空）
 */
public record PromptRenderRequest(
        String tenantId,
        String promptCode,
        UUID versionId,
        Map<String, Object> variables
) {}
