package com.cudx.cloud.common.audit;

/**
 * 请求级审计上下文持有器（ThreadLocal，请求结束由拦截器自动清理）。
 */
public final class AuditRequestContextHolder {

    private static final ThreadLocal<AuditRequestContext> HOLDER = new ThreadLocal<>();

    /** 私有构造器，禁止外部实例化 */
    private AuditRequestContextHolder() {}

    /**
     * 绑定当前线程的审计请求上下文。
     *
     * @param context 请求审计上下文
     */
    public static void set(AuditRequestContext context) {
        HOLDER.set(context);
    }

    /**
     * 获取当前线程绑定的审计请求上下文。
     *
     * @return 请求审计上下文，未绑定时返回 {@code null}
     */
    public static AuditRequestContext get() {
        return HOLDER.get();
    }

    /**
     * 清理当前线程绑定的审计请求上下文，防止线程复用导致内存泄漏。
     */
    public static void clear() {
        HOLDER.remove();
    }
}
