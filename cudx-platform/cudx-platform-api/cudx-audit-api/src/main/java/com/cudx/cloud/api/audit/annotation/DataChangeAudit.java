package com.cudx.cloud.api.audit.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 数据变更审计声明式注解（极简模式：AOP 控开关 + MyBatis 拦截器自动采集 SQL）。
 * <p>
 * 只需在需要留痕的业务方法上标注变更原因，例如：
 * <pre>{@code
 * @DataChangeAudit("编辑用户信息")
 * public void updateUser(UUID userId, UpdateUserCommand cmd) { ... }
 *
 * // 对高敏删除/关键变更可按需开启变更前后行快照：
 * @DataChangeAudit(value = "删除组织机构", snapshot = true)
 * public void deleteOrg(UUID id) { ... }
 * }</pre>
 * <ul>
 *     <li>{@code module} 自动由当前微服务名（{@code spring.application.name}）推导；</li>
 *     <li>{@code table}、{@code action}、{@code bizId}、脱敏后的完整 {@code executedSql} 及影响行数均由底层 MyBatis 拦截器自动采集；</li>
 *     <li>未标注本注解的方法，拦截器直接跳过，零额外开销；</li>
 *     <li>默认仅记录脱敏 SQL（零额外 DB 查询）；设置 {@code snapshot = true} 时自动在事务内补采 {@code beforeData}/{@code afterData}。</li>
 * </ul>
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface DataChangeAudit {

    /**
     * 变更原因说明（唯一推荐填写的属性，如 {@code "编辑用户信息"}）。
     *
     * @return 变更原因
     */
    String value() default "";

    /**
     * 是否开启变更前/后行快照采集（默认 {@code false}，仅记录脱敏后的执行 SQL 与影响行数）。
     *
     * @return 开启快照返回 {@code true}
     */
    boolean snapshot() default false;

    /**
     * 可选业务模块覆盖值；留空时自动从 {@code spring.application.name} 推导（如 {@code cudx-system-service} → {@code system}）。
     *
     * @return 业务模块标识
     */
    String module() default "";

    /**
     * 可选关联工单号。
     *
     * @return 工单号
     */
    String ticketNo() default "";
}
