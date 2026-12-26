package com.cudx.cloud.common.i18n;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.context.support.ReloadableResourceBundleMessageSource;
import org.springframework.validation.Validator;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.i18n.AcceptHeaderLocaleResolver;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/**
 * CUDX 平台统一国际化自动装配。
 * <p>
 * 基于标准 HTTP {@code Accept-Language} 请求头解析区域，并提供分层自治的 {@link MessageSource}：
 * 优先查找各微服务自身的 {@code classpath:i18n/messages} 业务词条包，未命中时自动回退至公共
 * {@code classpath:i18n/cudx-common-messages} 词条包；Servlet 专属配置隔离在独立内部配置类中，
 * 确保 WebFlux 网关无 {@code spring-webmvc} 依赖时安全启动。
 */
@AutoConfiguration
public class CudxI18nAutoConfiguration {

    /**
     * 注册统一主多语言消息源：服务自身 {@code classpath:i18n/messages} 优先，公共
     * {@code classpath:i18n/cudx-common-messages} 兜底。
     *
     * @return 统一消息源
     */
    @Bean(name = "cudxMessageSource")
    @Primary
    @ConditionalOnMissingBean(name = "cudxMessageSource")
    public MessageSource cudxMessageSource() {
        ReloadableResourceBundleMessageSource source = new ReloadableResourceBundleMessageSource();
        source.setBasenames("classpath:i18n/messages", "classpath:i18n/cudx-common-messages");
        source.setDefaultEncoding(StandardCharsets.UTF_8.name());
        source.setFallbackToSystemLocale(false);
        source.setUseCodeAsDefaultMessage(false);
        return source;
    }

    /**
     * Servlet 微服务专属区域解析配置（与 WebFlux 网关类加载隔离）。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnClass({LocaleResolver.class, AcceptHeaderLocaleResolver.class})
    static class ServletLocaleConfiguration {

        /**
         * 注册基于 {@code Accept-Language} 的区域解析器（默认简体中文）。
         *
         * @return Servlet 区域解析器
         */
        @Bean
        @ConditionalOnMissingBean(LocaleResolver.class)
        LocaleResolver localeResolver() {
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

    /**
     * Servlet 参数校验（Jakarta Bean Validation）消息源绑定配置，使 {@code @NotBlank(message = "{...}")}
     * 自动复用 {@code cudxMessageSource} 按请求语言翻译。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnClass(
            value = {WebMvcConfigurer.class, LocalValidatorFactoryBean.class},
            name = "jakarta.validation.Validator"
    )
    static class ServletValidationI18nConfiguration {

        /**
         * 注册绑定了 {@code cudxMessageSource} 的 Bean Validation 校验器。
         *
         * @param cudxMessageSource 统一多语言消息源
         * @return MVC 校验配置器
         */
        @Bean
        WebMvcConfigurer cudxValidationI18nConfigurer(@Qualifier("cudxMessageSource") MessageSource cudxMessageSource) {
            return new WebMvcConfigurer() {
                @Override
                public Validator getValidator() {
                    LocalValidatorFactoryBean factoryBean = new LocalValidatorFactoryBean();
                    factoryBean.setValidationMessageSource(cudxMessageSource);
                    return factoryBean;
                }
            };
        }
    }
}
