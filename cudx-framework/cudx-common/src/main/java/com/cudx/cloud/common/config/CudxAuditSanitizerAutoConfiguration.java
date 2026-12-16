package com.cudx.cloud.common.config;

import com.cudx.cloud.common.audit.AuditSanitizer;
import com.cudx.cloud.common.audit.AuditSanitizerProperties;
import jakarta.annotation.PostConstruct;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * 审计脱敏敏感字段配置自动装配。
 * <p>
 * 将配置文件中的 {@code cudx.audit.sanitizer.*} 脱敏关键字列表同步至 {@link AuditSanitizer}，
 * 覆盖所有引入 {@code cudx-common} 的微服务（包含数据变更 SQL 脱敏与审计中心落库脱敏）。
 */
@AutoConfiguration
@EnableConfigurationProperties(AuditSanitizerProperties.class)
public class CudxAuditSanitizerAutoConfiguration {

    private final AuditSanitizerProperties properties;

    /**
     * 构造审计脱敏自动装配类。
     *
     * @param properties 脱敏敏感字段配置属性
     */
    public CudxAuditSanitizerAutoConfiguration(AuditSanitizerProperties properties) {
        this.properties = properties;
    }

    /**
     * 容器初始化完成后将配置中的脱敏字段词表加载至 {@link AuditSanitizer}。
     */
    @PostConstruct
    public void applySanitizerKeywords() {
        AuditSanitizer.configure(
                properties.getSecretKeywords(),
                properties.getPhoneKeywords(),
                properties.getEmailKeywords()
        );
    }
}
