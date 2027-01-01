package com.cudx.cloud.system.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** 启用系统管理服务的定时任务，用于重试字典缓存版本更新。 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class SystemSchedulingConfiguration {
}
