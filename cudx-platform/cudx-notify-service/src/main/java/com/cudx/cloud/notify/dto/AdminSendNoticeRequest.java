package com.cudx.cloud.notify.dto;

import java.util.List;

/**
 * 管理员手动发送站内信请求体。
 *
 * @param title        通知标题
 * @param content      通知正文
 * @param category     消息分类（默认 SYSTEM）
 * @param level        紧急级别（默认 INFO）
 * @param linkUrl      点击跳转前端路径（可选）
 * @param targetType   发送范围（USER 指定用户 / ALL 全体启用用户，默认 USER）
 * @param recipientIds 目标接收人用户 ID 列表（targetType 为 USER 时必填）
 */
public record AdminSendNoticeRequest(
        String title,
        String content,
        String category,
        String level,
        String linkUrl,
        String targetType,
        List<String> recipientIds
) {
}
