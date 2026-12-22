package com.cudx.cloud.common.web;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标记控制器跳过 {@code cudx-common} 的统一 API 路径前缀自动挂载。
 *
 * <p>适用于以下场景：
 * <ul>
 *     <li>协议级根路径端点（如 {@code /.well-known/**}、{@code /oauth2/**}）</li>
 *     <li>需要完全自定义路径结构的特殊控制器</li>
 * </ul>
 * 注：若控制器类级 {@code @RequestMapping} 已显式以 {@code /api/} 开头（例如 {@code /api/v2/...}），
 * 自动装配也会自动跳过叠加，防止重复拼接前缀。
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface IgnoreApiPrefix {
}
