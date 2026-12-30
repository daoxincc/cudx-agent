package com.cudx.cloud.common.security;

import cn.hutool.core.util.StrUtil;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.exception.CommonErrorCode;
import io.micrometer.context.ContextExecutorService;
import io.micrometer.context.ContextSnapshot;
import io.micrometer.context.ContextSnapshotFactory;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.function.Supplier;

/**
 * 请求级用户上下文持有器（基于 ThreadLocal + Micrometer Context Propagation）。
 * <p>
 * <ul>
 *     <li>单线程请求链路：由安全拦截器在请求入口绑定、{@code afterCompletion} 自动清理；</li>
 *     <li>跨线程 / 虚拟线程 / {@code CompletableFuture}：统一使用 {@link #wrap(Runnable)}、{@link #wrapSupplier(Supplier)}、{@link #wrapCallable(Callable)}
 *     或 {@link #wrapExecutor(ExecutorService)} 自动捕获并透传上下文，严禁手写无清理的裸线程切换；</li>
 *     <li>Reactor / {@code @Async}：通过 SPI {@link UserContextThreadLocalAccessor} 与自动装配自动完成上下文传播。</li>
 * </ul>
 */
public final class UserContextHolder {

    /** Micrometer ContextRegistry 全局注册键 */
    public static final String CONTEXT_KEY = "cudx.user.context";

    private static final ThreadLocal<UserContext> HOLDER = new ThreadLocal<>();
    private static final ContextSnapshotFactory SNAPSHOT_FACTORY = ContextSnapshotFactory.builder().build();

    /** 私有构造器，禁止外部实例化 */
    private UserContextHolder() {
    }

    /**
     * 绑定当前线程的用户上下文。
     *
     * @param context 已认证用户上下文
     */
    public static void set(UserContext context) {
        if (context == null) {
            HOLDER.remove();
            return;
        }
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
     * 获取当前已认证用户上下文，未绑定或未通过认证时抛出 401 业务异常。
     *
     * @return 已认证用户上下文
     */
    public static UserContext requireUser() {
        UserContext user = HOLDER.get();
        if (user == null || !user.isAuthenticated()) {
            // 未登录或会话已失效
            throw BusinessException.of(CommonErrorCode.AUTH_SESSION_EXPIRED);
        }
        return user;
    }

    /**
     * 获取当前已认证用户的租户标识，缺失登录态或租户上下文时按 Fail-Closed 策略抛出 401。
     *
     * @return 去空白后的租户标识
     */
    public static String requireTenantId() {
        UserContext user = requireUser();
        if (StrUtil.isBlank(user.tenantId())) {
            // 未登录或缺少租户上下文
            throw BusinessException.of(CommonErrorCode.AUTH_TENANT_MISSING);
        }
        return user.tenantId().trim();
    }

    /**
     * 获取当前线程用户的租户标识，未绑定或为空时安全回退至默认租户（不抛异常）。
     *
     * @return 租户标识或默认租户
     */
    public static String tenantIdOrDefault() {
        UserContext user = HOLDER.get();
        return user == null
                ? TenantConstants.DEFAULT_TENANT
                : StrUtil.blankToDefault(user.tenantId(), TenantConstants.DEFAULT_TENANT);
    }

    /**
     * 清理当前线程绑定的用户上下文，防止线程复用导致串号或内存泄漏。
     */
    public static void clear() {
        HOLDER.remove();
    }

    /**
     * 捕获当前线程上下文并包装 {@link Runnable}，在目标线程执行时自动恢复并在结束后还原/清理。
     *
     * @param task 原始异步任务
     * @return 已绑定上下文传播能力的任务
     */
    public static Runnable wrap(Runnable task) {
        ContextSnapshot snapshot = SNAPSHOT_FACTORY.captureAll();
        return snapshot.wrap(task);
    }

    /**
     * 捕获当前线程上下文并包装 {@link Callable}，在目标线程执行时自动恢复并在结束后还原/清理。
     *
     * @param task 原始异步任务
     * @param <T>  返回值类型
     * @return 已绑定上下文传播能力的任务
     */
    public static <T> Callable<T> wrapCallable(Callable<T> task) {
        ContextSnapshot snapshot = SNAPSHOT_FACTORY.captureAll();
        return snapshot.wrap(task);
    }

    /**
     * 捕获当前线程上下文并包装 {@link Supplier}（适用于 {@code CompletableFuture.supplyAsync}）。
     *
     * @param supplier 原始异步供应器
     * @param <T>      返回值类型
     * @return 已绑定上下文传播能力的供应器
     */
    public static <T> Supplier<T> wrapSupplier(Supplier<T> supplier) {
        // 在提交线程捕获 Micrometer 上下文快照，工作线程执行前自动恢复并在退出作用域时清理还原
        ContextSnapshot snapshot = SNAPSHOT_FACTORY.captureAll();
        return () -> {
            try (ContextSnapshot.Scope ignored = snapshot.setThreadLocals()) {
                return supplier.get();
            }
        };
    }

    /**
     * 包装 {@link ExecutorService}（含 Java 21 虚拟线程执行器），自动将提交线程的上下文透传至工作线程。
     *
     * @param delegate 原始执行器
     * @return 支持上下文自动透传的执行器包装实例
     */
    public static ExecutorService wrapExecutor(ExecutorService delegate) {
        return ContextExecutorService.wrap(delegate, SNAPSHOT_FACTORY::captureAll);
    }

    /**
     * 在显式指定的用户上下文中执行给定逻辑，并在结束时安全还原原线程上下文（防止线程复用串号）。
     *
     * @param context 目标用户上下文（允许为空）
     * @param action  执行动作
     * @param <T>     返回值类型
     * @return 动作返回值
     */
    public static <T> T runWith(UserContext context, Supplier<T> action) {
        // 保存原线程上下文以便在 finally 中精确恢复，防止线程池复用导致的身份串号
        UserContext previous = HOLDER.get();
        if (context != null) {
            HOLDER.set(context);
        } else {
            HOLDER.remove();
        }
        try {
            return action.get();
        } finally {
            if (previous != null) {
                HOLDER.set(previous);
            } else {
                HOLDER.remove();
            }
        }
    }
}
