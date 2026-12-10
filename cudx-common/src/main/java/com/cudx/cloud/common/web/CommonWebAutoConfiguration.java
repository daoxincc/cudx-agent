package com.cudx.cloud.common.web;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 面向所有 Servlet 微服务的共享 Web 安全与异常自动装配。
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class CommonWebAutoConfiguration implements WebMvcConfigurer {

    /**
     * 注册统一身份解析与功能权限校验拦截器 Bean。
     *
     * @return 权限拦截器实例
     */
    @Bean
    @ConditionalOnMissingBean
    public SecurityPermissionInterceptor securityPermissionInterceptor() {
        return new SecurityPermissionInterceptor();
    }

    /**
     * 注册全局统一异常处理器 Bean。
     *
     * @return 全局异常处理器实例
     */
    @Bean
    @ConditionalOnMissingBean
    public CommonGlobalExceptionHandler commonGlobalExceptionHandler() {
        return new CommonGlobalExceptionHandler();
    }

    /**
     * 将权限拦截器挂载至所有 {@code /api/**} 业务接口路径。
     *
     * @param registry Spring MVC 拦截器注册器
     */
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(securityPermissionInterceptor())
                .addPathPatterns("/api/**");
    }
}
