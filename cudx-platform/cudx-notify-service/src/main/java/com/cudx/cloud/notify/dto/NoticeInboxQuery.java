package com.cudx.cloud.notify.dto;

import lombok.Data;

/**
 * 站内信收件箱分页查询条件。
 */
@Data
public class NoticeInboxQuery {

    /**
     * 是否仅查看未读消息（为空或 {@code false} 表示查看全部）。
     */
    private Boolean onlyUnread;

    /**
     * 按消息分类筛选（可选）。
     */
    private String category;

    /**
     * 标题/正文关键字模糊检索（可选）。
     */
    private String keyword;

    /**
     * 页码（从 1 开始）。
     */
    private Integer pageNum = 1;

    /**
     * 每页大小（默认 20，最大 100）。
     */
    private Integer pageSize = 20;
}
