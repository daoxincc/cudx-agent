package com.cudx.cloud.common.audit;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * 审计数据脱敏敏感字段关键字配置（前缀 {@code cudx.audit.sanitizer}）。
 * <p>
 * 支持在各微服务 {@code application.yml} 或 Nacos 配置中心集中维护脱敏字段关键字列表，
 * 未显式配置时自动启用内置安全默认词表。
 */
@ConfigurationProperties(prefix = "cudx.audit.sanitizer")
public class AuditSanitizerProperties {

    /**
     * 密钥/密码类全掩码（{@code ***REDACTED***}）字段关键字列表（大小写不敏感，支持包含匹配）。
     */
    private List<String> secretKeywords = new ArrayList<>(AuditSanitizer.DEFAULT_SECRET_KEYWORDS);

    /**
     * 手机号/电话类掩码（保留前 3 后 4 位）字段关键字列表。
     */
    private List<String> phoneKeywords = new ArrayList<>(AuditSanitizer.DEFAULT_PHONE_KEYWORDS);

    /**
     * 邮箱类掩码（保留首字符与域名）字段关键字列表。
     */
    private List<String> emailKeywords = new ArrayList<>(AuditSanitizer.DEFAULT_EMAIL_KEYWORDS);

    /** 获取密钥/密码类脱敏字段关键字列表。 */
    public List<String> getSecretKeywords() {
        return secretKeywords;
    }

    /** 设置密钥/密码类脱敏字段关键字列表。 */
    public void setSecretKeywords(List<String> secretKeywords) {
        this.secretKeywords = secretKeywords != null ? secretKeywords : new ArrayList<>();
    }

    /** 获取手机号类脱敏字段关键字列表。 */
    public List<String> getPhoneKeywords() {
        return phoneKeywords;
    }

    /** 设置手机号类脱敏字段关键字列表。 */
    public void setPhoneKeywords(List<String> phoneKeywords) {
        this.phoneKeywords = phoneKeywords != null ? phoneKeywords : new ArrayList<>();
    }

    /** 获取邮箱类脱敏字段关键字列表。 */
    public List<String> getEmailKeywords() {
        return emailKeywords;
    }

    /** 设置邮箱类脱敏字段关键字列表。 */
    public void setEmailKeywords(List<String> emailKeywords) {
        this.emailKeywords = emailKeywords != null ? emailKeywords : new ArrayList<>();
    }
}
