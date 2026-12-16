package com.cudx.cloud.api.job.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 声明分布式定时任务处理器方法。
 * <p>
 * 标注在任意 Spring Bean 的公有方法上后，{@code cudx-job-api} 启动时会自动扫描注册；
 * 调度中心（{@code cudx-job-service}）可通过 Nacos 发现目标实例并按处理器名称触发执行。
 * <p>
 * 方法签名支持：
 * <ul>
 *     <li>无参或单参数 {@link com.cudx.cloud.api.job.model.JobContext}</li>
 *     <li>返回值支持 {@link com.cudx.cloud.api.job.model.JobResult}、{@link String} 或 {@code void}</li>
 * </ul>
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface CudxJob {

    /**
     * 处理器唯一名称（同服务内唯一，与任务配置中的 {@code handler_name} 对应）。
     *
     * @return 处理器名称
     */
    String value();

    /**
     * 处理器简要说明（可选，供控制台下拉展示）。
     *
     * @return 处理器描述
     */
    String description() default "";
}
