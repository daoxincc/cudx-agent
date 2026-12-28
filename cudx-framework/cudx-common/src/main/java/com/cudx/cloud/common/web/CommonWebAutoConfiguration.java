package com.cudx.cloud.common.web;

import com.cudx.cloud.common.security.AllowedOrgRefResolver;
import com.cudx.cloud.common.security.InternalAuthSigner;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 面向所有 Servlet 微服务的共享 Web 安全、统一 API 前缀与异常自动装配。
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableConfigurationProperties(CudxApiPrefixProperties.class)
public class CommonWebAutoConfiguration implements WebMvcConfigurer {

    /** 显式版本号前缀识别标记，防止 /api/v1 或 /api/v2 控制器被重复叠加前缀 */
    private static final String EXPLICIT_API_ROOT = "/api/";

    private final CudxApiPrefixProperties apiPrefixProperties;
    private final ObjectProvider<InternalAuthSigner> internalAuthSignerProvider;
    private final ObjectProvider<AllowedOrgRefResolver> allowedOrgRefResolverProvider;

    /**
     * 构造共享 Web 自动装配（无内部签名器提供者，供单元测试使用）。
     *
     * @param apiPrefixProperties 统一 API 路径前缀配置属性
     */
    public CommonWebAutoConfiguration(CudxApiPrefixProperties apiPrefixProperties) {
        this(apiPrefixProperties, null, null);
    }

    /**
     * 构造共享 Web 自动装配（兼容 2 参构造器）。
     *
     * @param apiPrefixProperties        统一 API 路径前缀配置属性
     * @param internalAuthSignerProvider 内部服务间签名校验器提供者
     */
    public CommonWebAutoConfiguration(
            CudxApiPrefixProperties apiPrefixProperties,
            ObjectProvider<InternalAuthSigner> internalAuthSignerProvider) {
        this(apiPrefixProperties, internalAuthSignerProvider, null);
    }

    /**
     * 构造共享 Web 自动装配（Spring 自动装配入口）。
     *
     * @param apiPrefixProperties           统一 API 路径前缀配置属性
     * @param internalAuthSignerProvider    内部服务间签名校验器提供者
     * @param allowedOrgRefResolverProvider 大组织集合外置引用解析器提供者
     */
    @Autowired
    public CommonWebAutoConfiguration(
            CudxApiPrefixProperties apiPrefixProperties,
            ObjectProvider<InternalAuthSigner> internalAuthSignerProvider,
            ObjectProvider<AllowedOrgRefResolver> allowedOrgRefResolverProvider) {
        this.apiPrefixProperties = apiPrefixProperties;
        this.internalAuthSignerProvider = internalAuthSignerProvider;
        this.allowedOrgRefResolverProvider = allowedOrgRefResolverProvider;
    }

    /**
     * 注册统一身份解析与功能权限校验拦截器 Bean。
     *
     * @return 权限拦截器实例
     */
    @Bean
    @ConditionalOnMissingBean
    public SecurityPermissionInterceptor securityPermissionInterceptor() {
        InternalAuthSigner signer = internalAuthSignerProvider != null
                ? internalAuthSignerProvider.getIfAvailable()
                : null;
        AllowedOrgRefResolver refResolver = allowedOrgRefResolverProvider != null
                ? allowedOrgRefResolverProvider.getIfAvailable()
                : null;
        return new SecurityPermissionInterceptor(signer, refResolver);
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
     * 为符合条件的业务 {@code @RestController} 统一挂载 API 路径前缀（默认 {@code /api/v1}）。
     *
     * <p>此配置作用于 Spring MVC 的 {@code RequestMappingHandlerMapping}，
     * 会同步反映到实际路由匹配、拦截器匹配以及 OpenAPI ({@code /v3/api-docs}) 文档中。
     *
     * @param configurer Spring MVC 路径匹配配置器
     */
    @Override
    public void configurePathMatch(PathMatchConfigurer configurer) {
        if (!apiPrefixProperties.isEnabled()) {
            return;
        }
        String normalizedPrefix = apiPrefixProperties.normalizedPrefix();
        if (!StringUtils.hasText(normalizedPrefix)) {
            return;
        }
        configurer.addPathPrefix(normalizedPrefix, this::shouldApplyApiPrefix);
    }

    /**
     * 判断指定控制器类是否应自动挂载统一 API 路径前缀。
     *
     * @param handlerType 控制器类对象
     * @return {@code true} 表示自动挂载前缀；{@code false} 表示跳过
     */
    boolean shouldApplyApiPrefix(Class<?> handlerType) {
        if (handlerType == null) {
            return false;
        }
        if (!AnnotatedElementUtils.hasAnnotation(handlerType, RestController.class)) {
            return false;
        }
        String basePackage = apiPrefixProperties.getBasePackage();
        if (StringUtils.hasText(basePackage) && !handlerType.getName().startsWith(basePackage)) {
            return false;
        }
        if (AnnotatedElementUtils.hasAnnotation(handlerType, IgnoreApiPrefix.class)) {
            return false;
        }
        return !hasExplicitApiPrefix(handlerType, apiPrefixProperties.normalizedPrefix());
    }

    /**
     * 检查控制器类级 {@code @RequestMapping} 是否已显式声明 API 路径前缀（如 {@code /api/v1} 或 {@code /api/v2}）。
     *
     * @param handlerType      控制器类对象
     * @param normalizedPrefix 当前配置的规范化前缀
     * @return 若任一类级路径已含显式 API 前缀则返回 {@code true}
     */
    private boolean hasExplicitApiPrefix(Class<?> handlerType, String normalizedPrefix) {
        RequestMapping mapping = AnnotatedElementUtils.findMergedAnnotation(handlerType, RequestMapping.class);
        if (mapping == null || mapping.path().length == 0) {
            return false;
        }
        for (String path : mapping.path()) {
            if (!StringUtils.hasText(path)) {
                continue;
            }
            String normalizedPath = path.startsWith("/") ? path : "/" + path;
            if (normalizedPath.equals(normalizedPrefix)
                    || normalizedPath.startsWith(normalizedPrefix + "/")
                    || normalizedPath.equals("/api")
                    || normalizedPath.startsWith(EXPLICIT_API_ROOT)) {
                return true;
            }
        }
        return false;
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
