package com.cudx.cloud.common.mybatis.pg;

/**
 * 测试用多租户拦截器线程级开关，仅在显式开启多租户自动改写验证的测试方法内生效。
 */
public final class TestTenantSwitch {

    private static final ThreadLocal<Boolean> ENABLED = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private TestTenantSwitch() {
    }

    /**
     * 为当前线程启用多租户自动 SQL 拦截。
     */
    public static void enable() {
        ENABLED.set(Boolean.TRUE);
    }

    /**
     * 关闭并清理当前线程的多租户自动 SQL 拦截状态。
     */
    public static void disable() {
        ENABLED.remove();
    }

    /**
     * 判断当前线程是否启用了多租户自动 SQL 拦截。
     *
     * @return 启用返回 {@code true}
     */
    public static boolean isEnabled() {
        return Boolean.TRUE.equals(ENABLED.get());
    }
}
