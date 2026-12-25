package com.cudx.cloud.common.audit;

import com.cudx.cloud.common.logging.CudxTraceIdConverter;
import io.micrometer.context.ThreadLocalAccessor;
import org.slf4j.MDC;

/**
 * {@link AuditRequestContextHolder} 与日志 MDC TraceId 的 Micrometer Context Propagation 适配器。
 * <p>
 * 配合 {@code UserContextHolder.wrap*}、{@code @Async} 与 Reactor 自动传播，
 * 保障跨虚拟线程、线程池与反应式回调时 {@code traceId}、{@code clientIp}、{@code requestUri} 与日志 MDC 不丢失。
 */
public class AuditRequestContextThreadLocalAccessor implements ThreadLocalAccessor<AuditRequestContext> {

    /** 传播键名。 */
    public static final String CONTEXT_KEY = "cudx.audit.request.context";

    /**
     * 返回该传播器在上下文快照中的唯一键名。
     *
     * @return 上下文键名
     */
    @Override
    public Object key() {
        return CONTEXT_KEY;
    }

    /**
     * 捕获当前线程绑定的审计请求上下文。
     *
     * @return 当前线程的审计上下文（可为 {@code null}）
     */
    @Override
    public AuditRequestContext getValue() {
        return AuditRequestContextHolder.get();
    }

    /**
     * 将审计请求上下文恢复到目标线程，并同步写入日志 MDC TraceId。
     *
     * @param value 目标审计上下文
     */
    @Override
    public void setValue(AuditRequestContext value) {
        AuditRequestContextHolder.set(value);
        if (value != null && value.traceId() != null && !value.traceId().isBlank()) {
            MDC.put(CudxTraceIdConverter.MDC_TRACE_ID_KEY, value.traceId());
        } else {
            MDC.remove(CudxTraceIdConverter.MDC_TRACE_ID_KEY);
        }
    }

    /**
     * 清理目标线程的审计上下文与 MDC TraceId。
     */
    @Override
    public void setValue() {
        AuditRequestContextHolder.clear();
        MDC.remove(CudxTraceIdConverter.MDC_TRACE_ID_KEY);
    }
}
