package com.cudx.cloud.workflow.dto;

import com.cudx.cloud.api.workflow.enums.AddSignMode;

/**
 * 人工审批任务加签请求（支持前加签 BEFORE / 后加签 AFTER）。
 *
 * @param mode     加签模式（BEFORE：前加签；AFTER：后加签）
 * @param userId   被加签人用户 ID
 * @param userName 被加签人姓名
 * @param comment  加签说明
 */
public record AddSignTaskRequest(
        AddSignMode mode,
        String userId,
        String userName,
        String comment
) {}
