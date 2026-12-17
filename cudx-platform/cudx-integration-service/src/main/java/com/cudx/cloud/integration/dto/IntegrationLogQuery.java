package com.cudx.cloud.integration.dto;

/**
 * 外部接口调用日志分页查询条件。
 */
public record IntegrationLogQuery(
        String keyword,
        String protocol,
        String callerModule,
        Boolean success,
        Integer pageNum,
        Integer pageSize
) {
    public int safePageNum() {
        return (pageNum == null || pageNum < 1) ? 1 : pageNum;
    }

    public int safePageSize() {
        if (pageSize == null || pageSize < 1) {
            return 20;
        }
        return Math.min(pageSize, 100);
    }
}
