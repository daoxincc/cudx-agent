package com.cudx.cloud.common.openapi;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 统一的 Swagger (SpringDoc OpenAPI 3) + Knife4j 自动装配。
 * 仅对 Servlet 业务微服务生效，自动注入服务元信息与全局 JWT Bearer 鉴权方案。
 */
@AutoConfiguration
@ConditionalOnClass(OpenAPI.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class CommonOpenApiAutoConfiguration implements WebMvcConfigurer {

    private static final String BEARER_AUTH = "BearerAuth";

    @Bean
    @ConditionalOnMissingBean
    public OpenAPI cudxOpenAPI(
            @Value("${cudx.openapi.title:${spring.application.name:CUDX Agent Service}}") String title,
            @Value("${cudx.openapi.description:CUDX Agent Platform OpenAPI 3 Documentation}") String description,
            @Value("${cudx.openapi.version:0.1.0}") String version
    ) {
        return new OpenAPI()
                .addServersItem(new Server().url("/").description("当前服务 / 网关地址"))
                .info(new Info()
                        .title(title)
                        .description(description)
                        .version(version))
                .addSecurityItem(new SecurityRequirement().addList(BEARER_AUTH))
                .components(new Components()
                        .addSecuritySchemes(BEARER_AUTH, new SecurityScheme()
                                .name("Authorization")
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .bearerFormat("JWT")
                                .description("请输入登录后获取的 JWT Token（无需手动加 Bearer 前缀）")));
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("doc.html")
                .addResourceLocations("classpath:/META-INF/resources/");
        registry.addResourceHandler("/webjars/**")
                .addResourceLocations("classpath:/META-INF/resources/webjars/");
    }
}
