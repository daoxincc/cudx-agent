package com.cudx.cloud.common.i18n;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.support.ReloadableResourceBundleMessageSource;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.i18n.AcceptHeaderLocaleResolver;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/**
 * CUDX 平台统一国际化自动装配。
 * <p>
 * 基于标准 HTTP {@code Accept-Language} 请求头解析区域，并提供可按模块扩展的 {@link MessageSource}。
 */
@AutoConfiguration
public class CudxI18nAutoConfiguration {

    /**
     * 注册多语言消息源：同时加载公共消息包与各微服务可选的 {@code classpath:i18n/messages} 扩展包。
     *
     * @return 统一消息源
     */
    @Bean
    @ConditionalOnMissingBean(name = "cudxMessageSource")
    public MessageSource cudxMessageSource() {
        ReloadableResourceBundleMessageSource source = new ReloadableResourceBundleMessageSource();
        source.setBasenames("classpath:i18n/cudx-common-messages", "classpath:i18n/messages");
        source.setDefaultEncoding(StandardCharsets.UTF_8.name());
        source.setFallbackToSystemLocale(false);
        source.setUseCodeAsDefaultMessage(false);
        return source;
    }

    /**
     * 在 Servlet 微服务中注册基于 {@code Accept-Language} 的区域解析器（默认简体中文）。
     *
     * @return Servlet 区域解析器
     */
    @Bean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnMissingBean(LocaleResolver.class)
    public LocaleResolver localeResolver() {
        AcceptHeaderLocaleResolver resolver = new AcceptHeaderLocaleResolver();
        resolver.setDefaultLocale(Locale.SIMPLIFIED_CHINESE);
        resolver.setSupportedLocales(List.of(
                Locale.SIMPLIFIED_CHINESE,
                Locale.US,
                Locale.ENGLISH,
                Locale.TRADITIONAL_CHINESE,
                Locale.JAPAN
        ));
        return resolver;
    }
}
