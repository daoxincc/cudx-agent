package com.cudx.cloud.common.security;

/**
 * 请求级用户上下文持有器（ThreadLocal，请求结束由拦截器自动清理）。
 */
public final class UserContextHolder {

    private static final ThreadLocal<UserContext> HOLDER = new ThreadLocal<>();

    private UserContextHolder() {}

    /**
     * 绑定当前线程的用户上下文。
     *
     * @param context 已认证用户上下文
     */
    public static void set(UserContext context) {
        HOLDER.set(context);
    }

    /**
     * 获取当前线程绑定的用户上下文。
     *
     * @return 用户上下文，未绑定时返回 {@code null}
     */
    public static UserContext get() {
        return HOLDER.get();
    }

    /**
     * 清理当前线程绑定的用户上下文，防止线程复用导致串号或内存泄漏。
     */
    public static void clear() {
        HOLDER.remove();
    }
}
