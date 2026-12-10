package com.cudx.cloud.common.audit;

/**
 * 请求级审计上下文持有器（ThreadLocal，请求结束由拦截器自动清理）。
 */
public final class AuditRequestContextHolder {

    private static final ThreadLocal<AuditRequestContext> HOLDER = new ThreadLocal<>();

    private AuditRequestContextHolder() {}

    public static void set(AuditRequestContext context) {
        HOLDER.set(context);
    }

    public static AuditRequestContext get() {
        return HOLDER.get();
    }

    public static void clear() {
        HOLDER.remove();
    }
}
