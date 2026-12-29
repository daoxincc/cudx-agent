package com.cudx.cloud.workflow.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 人工对账裁决请求（Wave 1 G2）。
 *
 * @param decision          裁决结论：{@code CONFIRMED_EFFECTIVE} 或 {@code CONFIRMED_REJECTED}
 * @param externalReceiptId 外部回执号（裁决为生效时必填）
 * @param comment           对账说明
 */
public record ReconcileActionRequest(
        @NotBlank(message = "对账裁决结论不能为空")
        String decision,
        String externalReceiptId,
        String comment
) {
}
