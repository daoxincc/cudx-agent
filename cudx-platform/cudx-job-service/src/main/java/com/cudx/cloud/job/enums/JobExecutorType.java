package com.cudx.cloud.job.enums;

/**
 * 定时任务执行器模式枚举。
 */
public enum JobExecutorType {
    /** 基于 Nacos 发现目标微服务并调用 {@code @CudxJob} 处理器 */
    BEAN,
    /** 直接向指定 URL 发起 HTTP POST/GET 调用 */
    HTTP
}
