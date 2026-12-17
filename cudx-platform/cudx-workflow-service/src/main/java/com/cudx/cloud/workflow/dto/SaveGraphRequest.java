package com.cudx.cloud.workflow.dto;

/**
 * 保存流程画布与动态表单草稿请求。
 *
 * @param draftGraph Vue Flow 转换后的 DAG 图 JSON 字符串
 * @param draftForm  动态表单字段配置 JSON 数组字符串
 */
public record SaveGraphRequest(
        String draftGraph,
        String draftForm
) {}
