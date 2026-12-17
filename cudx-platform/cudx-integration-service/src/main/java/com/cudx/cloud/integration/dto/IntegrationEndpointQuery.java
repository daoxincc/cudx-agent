package com.cudx.cloud.integration.dto;

import java.util.UUID;

/**
 * 外部接口定义分页查询条件。
 */
public record IntegrationEndpointQuery(
        UUID systemId,
        String keyword,
        String protocol,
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
