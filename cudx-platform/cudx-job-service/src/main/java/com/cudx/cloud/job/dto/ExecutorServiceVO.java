package com.cudx.cloud.job.dto;

import com.cudx.cloud.api.job.dto.JobHandlerMeta;

import java.util.List;

/**
 * 在线微服务执行器视图（源自 Nacos 服务发现与处理器探测）。
 *
 * @param serviceName   Nacos 服务名
 * @param instanceCount 当前健康实例数
 * @param instances     实例地址列表（host:port）
 * @param handlers      已注册的 {@code @CudxJob} 处理器清单
 */
public record ExecutorServiceVO(
        String serviceName,
        int instanceCount,
        List<String> instances,
        List<JobHandlerMeta> handlers
) {
}
