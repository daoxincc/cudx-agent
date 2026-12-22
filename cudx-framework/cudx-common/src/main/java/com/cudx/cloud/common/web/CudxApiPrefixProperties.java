package com.cudx.cloud.common.web;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

/**
 * 面向所有 Servlet 微服务的统一 API 路径前缀配置属性。
 *
 * <p>默认自动为 {@code com.cudx.cloud.} 包下所有未显式声明 {@code /api/} 前缀且未标注
 * {@link IgnoreApiPrefix} 的 {@code @RestController} 挂载 {@code /api/v1} 前缀，
 * 避免各微服务在每个控制器中重复硬编码 {@code /api/v1}。
 */
@ConfigurationProperties(prefix = "cudx.web.api")
public class CudxApiPrefixProperties {

    /**
     * 是否启用统一 API 路径前缀自动挂载，默认开启。
     */
    private boolean enabled = true;

    /**
     * 统一挂载的 API 路径前缀，默认为 {@code /api/v1}。
     */
    private String prefix = "/api/v1";

    /**
     * 生效的基础包名前缀，防止误伤 Spring Boot Actuator、SpringDoc、OAuth2 等第三方框架端点。
     */
    private String basePackage = "com.cudx.cloud.";

    /**
     * 获取是否启用统一 API 路径前缀。
     *
     * @return 是否启用
     */
    public boolean isEnabled() {
        return enabled;
    }

    /**
     * 设置是否启用统一 API 路径前缀。
     *
     * @param enabled 是否启用
     */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /**
     * 获取配置的原始路径前缀。
     *
     * @return 路径前缀
     */
    public String getPrefix() {
        return prefix;
    }

    /**
     * 设置统一 API 路径前缀。
     *
     * @param prefix 路径前缀
     */
    public void setPrefix(String prefix) {
        this.prefix = prefix;
    }

    /**
     * 获取生效的基础包名前缀。
     *
     * @return 基础包名前缀
     */
    public String getBasePackage() {
        return basePackage;
    }

    /**
     * 设置生效的基础包名前缀。
     *
     * @param basePackage 基础包名前缀
     */
    public void setBasePackage(String basePackage) {
        this.basePackage = basePackage;
    }

    /**
     * 返回规范化后的路径前缀（确保以 {@code /} 开头且不以 {@code /} 结尾）。
     *
     * @return 规范化后的路径前缀；配置为空或仅含斜杠时返回空字符串
     */
    public String normalizedPrefix() {
        if (!StringUtils.hasText(prefix)) {
            return "";
        }
        String trimmed = prefix.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        if (trimmed.isEmpty()) {
            return "";
        }
        return trimmed.startsWith("/") ? trimmed : "/" + trimmed;
    }
}
