package com.cudx.cloud.workflow.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.Map;

/**
 * 业务监听器未确认日志（{@code IN_PROGRESS}）人工核实对账请求。
 *
 * @param outcome   核实结论（{@code SUCCESS}：外部已生效；{@code FAILED}：外部未生效，允许重新执行）
 * @param variables 核实为 {@code SUCCESS} 时可选登记的同步回写变量
 * @param remark    人工核实备注说明
 */
@Schema(description = "业务监听器未确认日志人工核实对账请求")
public record ListenerLogReconcileRequest(
        @Schema(description = "核实结论：SUCCESS 或 FAILED")
        String outcome,
        @Schema(description = "核实为 SUCCESS 时可选登记的回写变量")
        Map<String, Object> variables,
        @Schema(description = "人工核实备注")
        String remark
) {}
