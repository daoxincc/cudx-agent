package com.cudx.cloud.common.logging;

import ch.qos.logback.classic.spi.ILoggingEvent;
import org.apache.skywalking.apm.toolkit.log.logback.v1.x.LogbackPatternConverter;

/**
 * 统一 TraceId Logback 转换器（兼容 {@code AsyncAppender} 异步日志）：
 * <ol>
 *   <li>若挂载了 SkyWalking Agent 并产生了有效链路 ID，优先输出 SkyWalking 原生 TraceId；</li>
 *   <li>若未挂载 Agent，则自动从 Logback 事件快照的 MDC（{@code traceId}）读取网关透传的雪花算法 TraceId；</li>
 *   <li>若非请求上下文（如启动日志、定时任务未注入 MDC），安全降级为 {@code TID:N/A}。</li>
 * </ol>
 */
public class CudxTraceIdConverter extends LogbackPatternConverter {

    public static final String MDC_TRACE_ID_KEY = "traceId";

    /**
     * 将日志事件转换为带 {@code TID:} 前缀的 TraceId 字符串。
     *
     * @param event Logback 日志事件
     * @return 格式化后的 TraceId 标识
     */
    @Override
    public String convert(ILoggingEvent event) {
        String swTid = super.convert(event);
        if (swTid != null && !swTid.isBlank()
                && !swTid.contains("N/A")
                && !swTid.contains("Ignored_Trace")) {
            return swTid;
        }
        if (event != null && event.getMDCPropertyMap() != null) {
            String mdcTraceId = event.getMDCPropertyMap().get(MDC_TRACE_ID_KEY);
            if (mdcTraceId != null && !mdcTraceId.isBlank()) {
                return "TID:" + mdcTraceId;
            }
        }
        return "TID:N/A";
    }
}
