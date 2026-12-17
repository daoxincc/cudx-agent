package com.cudx.cloud.workflow.dto;

/**
 * 工作流通用分页查询参数。
 *
 * @param keyword  关键字（可选）
 * @param status   状态过滤（可选）
 * @param pageNum  页码（从 1 开始）
 * @param pageSize 每页条数
 */
public record WorkflowPageQuery(
        String keyword,
        String status,
        int pageNum,
        int pageSize
) {
    public int safePageNum() {
        return Math.max(1, pageNum);
    }

    public int safePageSize() {
        return Math.min(100, Math.max(1, pageSize));
    }
}
