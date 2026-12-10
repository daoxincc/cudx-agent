package com.cudx.cloud.common.security;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 接口方法或控制器级功能权限校验注解（前后端双重鉴权的后端强校验入口）。
 * <p>
 * 管理员（{@code X-User-Admin: true}）自动放行；普通用户必须具备 {@link #value()} 指定的权限码（默认 ANY 满足其一即可）。
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface RequirePermission {

    /**
     * 所需权限码列表。
     */
    String[] value() default {};

    /**
     * 多权限码匹配模式，默认为 ANY（满足任一即可）。
     */
    MatchMode mode() default MatchMode.ANY;

    /**
     * 多权限码校验匹配模式枚举。
     */
    enum MatchMode {
        /** 满足任意一个权限码即放行 */
        ANY,
        /** 必须同时满足全部权限码才放行 */
        ALL
    }
}
