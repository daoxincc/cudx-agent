package com.cudx.cloud.runtime.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Agent 工具幂等与高危操作人工确认（HITL）策略配置。
 */
@Data
@Component
@ConfigurationProperties(prefix = "cudx.runtime.hitl")
public class ToolGovernanceProperties {

    /** 是否启用高危写工具人工确认拦截（默认开启，仅拦截高危 HTTP 方法）。 */
    private boolean enabled = true;

    /**
     * 触发人工确认的 HTTP 方法集合（默认仅拦截 DELETE 高危删除操作，
     * 企业可按需扩展为 {@code POST,PUT,PATCH,DELETE}）。
     */
    private List<String> approvalMethods = List.of("DELETE");

    /** 人工确认最长挂起等待秒数（默认 180 秒，超时按拒绝处理）。 */
    private long approvalTimeoutSeconds = 180L;

    /**
     * 判断指定 HTTP 方法是否属于写操作（需要执行幂等防重与透传 {@code Idempotency-Key}）。
     *
     * @param httpMethod HTTP 方法
     * @return 写操作返回 {@code true}
     */
    public boolean isWriteMethod(String httpMethod) {
        if (httpMethod == null || httpMethod.isBlank()) {
            return true;
        }
        String upper = httpMethod.trim().toUpperCase(Locale.ROOT);
        return !("GET".equals(upper) || "HEAD".equals(upper) || "OPTIONS".equals(upper));
    }

    /**
     * 判断指定 HTTP 方法是否需要挂起等待人工审批（HITL）。
     *
     * @param httpMethod HTTP 方法
     * @return 需要审批返回 {@code true}
     */
    public boolean requiresApproval(String httpMethod) {
        if (!enabled || httpMethod == null || httpMethod.isBlank() || approvalMethods == null) {
            return false;
        }
        String upper = httpMethod.trim().toUpperCase(Locale.ROOT);
        Set<String> normalized = new LinkedHashSet<>();
        for (String m : approvalMethods) {
            if (m != null && !m.isBlank()) {
                normalized.add(m.trim().toUpperCase(Locale.ROOT));
            }
        }
        return normalized.contains(upper);
    }
}
