package com.cudx.cloud.api.job.dto;

/**
 * 执行器已注册处理器元数据视图。
 *
 * @param handlerName 处理器唯一名称
 * @param description 处理器说明
 * @param beanClass   所在 Spring Bean 类名
 * @param methodName  方法名
 */
public record JobHandlerMeta(
        String handlerName,
        String description,
        String beanClass,
        String methodName
) {
}
