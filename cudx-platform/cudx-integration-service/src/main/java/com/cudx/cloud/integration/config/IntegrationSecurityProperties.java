package com.cudx.cloud.integration.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 外部接口集成中心安全出站、熔断与限流治理配置。
 */
@Data
@Component
@ConfigurationProperties(prefix = "cudx.integration.security")
public class IntegrationSecurityProperties {

    /**
     * 是否开启严格公网 SSRF 校验（{@code true} 禁止所有私有内网/回环 IP；
     * {@code false} 允许管理员接入受控企业内网业务系统，但始终禁止云元数据与非法协议）。
     */
    private boolean strictExternalOnly = false;

    /** 单次外部接口调用允许的最大超时毫秒数（默认 60 秒）。 */
    private int maxTimeoutMs = 60_000;

    /** 单次出站响应体允许读取的最大字节数（默认 5 MB，防止超大响应导致 OOM）。 */
    private int maxResponseBytes = 5 * 1024 * 1024;

    /** 返回给调用方的 rawBody 最大字符数（默认 262144 字符）。 */
    private int maxReturnBodyChars = 262_144;

    /** 单外部系统每分钟最大调用次数限制（滑动窗口限流，0 表示不限流）。 */
    private int maxCallsPerMinutePerSystem = 120;

    /** 连续传输/5xx 失败触发熔断的阈值次数（默认 5 次）。 */
    private int circuitFailureThreshold = 5;

    /** 熔断器打开后的冷却恢复时间（单位：秒，默认 30 秒）。 */
    private int circuitOpenSeconds = 30;

    /**
     * 受控写动作 HMAC-SHA256 验签共享密钥（Wave 1 G1）。
     * 未显式配置时自动回退读取环境变量 {@code CUDX_CONTROLLED_ACTION_SECRET} 或 {@code CUDX_INTERNAL_AUTH_SECRET}；
     * 若均为空则默认 fail-closed 拒绝所有受控写端点调用。
     */
    private String controlledActionSecret = "";

    /**
     * 解析当前生效的受控写动作 HMAC 共享密钥。
     *
     * @return 密钥字符串；未配置时返回空字符串
     */
    public String resolveControlledActionSecret() {
        if (controlledActionSecret != null && !controlledActionSecret.isBlank()) {
            return controlledActionSecret.trim();
        }
        String envAction = System.getenv("CUDX_CONTROLLED_ACTION_SECRET");
        if (envAction != null && !envAction.isBlank()) {
            return envAction.trim();
        }
        String envInternal = System.getenv("CUDX_INTERNAL_AUTH_SECRET");
        return envInternal != null ? envInternal.trim() : "";
    }
}
