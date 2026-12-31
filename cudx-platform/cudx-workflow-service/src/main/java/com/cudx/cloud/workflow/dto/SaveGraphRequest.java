package com.cudx.cloud.workflow.dto;

import java.time.OffsetDateTime;

/**
 * 保存流程画布与动态表单草稿请求。
 *
 * @param draftGraph        Vue Flow 转换后的 DAG 图 JSON 字符串
 * @param draftForm         动态表单字段配置 JSON 数组字符串
 * @param expectedUpdatedAt 期望的草稿最后更新时间（选填；传入时执行乐观锁校验，防止覆盖他人并发保存的草稿）
 */
public record SaveGraphRequest(
        String draftGraph,
        String draftForm,
        OffsetDateTime expectedUpdatedAt
) {

    /**
     * 兼容不携带乐观锁修订戳的构造器。
     *
     * @param draftGraph Vue Flow 转换后的 DAG 图 JSON 字符串
     * @param draftForm  动态表单字段配置 JSON 数组字符串
     */
    public SaveGraphRequest(String draftGraph, String draftForm) {
        this(draftGraph, draftForm, null);
    }
}
