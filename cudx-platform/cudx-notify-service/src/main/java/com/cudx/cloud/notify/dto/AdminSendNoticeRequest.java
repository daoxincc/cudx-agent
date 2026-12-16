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
 * @param recipientIds 目标接收人用户 ID 列表（为空时默认发送给当前操作人本人，便于联调测试）
 */
public record AdminSendNoticeRequest(
        String title,
        String content,
        String category,
        String level,
        String linkUrl,
        List<String> recipientIds
) {
}
