package com.cudx.cloud.common.api;

import java.util.List;

/**
 * 统一标准分页响应对象。
 *
 * @param records  当前页数据列表
 * @param total    总记录数
 * @param pageNum  当前页码（从 1 开始）
 * @param pageSize 每页条数
 */
public record PageResult<T>(
        List<T> records,
        long total,
        long pageNum,
        long pageSize
) {
    /**
     * 构造分页结果对象。
     *
     * @param records  当前页数据列表，为 {@code null} 时自动兜底为空列表
     * @param total    总记录数，小于 0 时自动归一为 0
     * @param pageNum  当前页码
     * @param pageSize 每页条数
     * @param <T>      记录元素类型
     * @return 分页结果对象
     */
    public static <T> PageResult<T> of(List<T> records, long total, long pageNum, long pageSize) {
        return new PageResult<>(records != null ? records : List.of(), Math.max(0, total), pageNum, pageSize);
    }

    /**
     * 构造空分页结果对象。
     *
     * @param pageNum  当前页码
     * @param pageSize 每页条数
     * @param <T>      记录元素类型
     * @return 空分页结果对象
     */
    public static <T> PageResult<T> empty(long pageNum, long pageSize) {
        return new PageResult<>(List.of(), 0L, pageNum, pageSize);
    }
}
