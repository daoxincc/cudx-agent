package com.cudx.cloud.common.security;

import org.springframework.core.env.Environment;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * SIT 与生产环境安全基线启动校验器。
 * <p>
 * 强制约束：
 * <ul>
 *     <li>本地/开发环境（{@code default} / {@code local} / {@code dev} / {@code quickstart} / {@code test}）允许使用默认开发凭证；</li>
 *     <li>SIT 与生产环境（{@code sit} / {@code prod} / {@code production} / {@code staging}）缺少关键密钥或仍使用默认密钥/弱凭证时直接拒绝启动。</li>
 * </ul>
 */
public final class SecurityBaselineValidator {

    /** 触发严格安全校验的运行环境 Profile 集合。 */
    private static final Set<String> STRICT_PROFILES = Set.of("sit", "prod", "production", "staging");

    /** 生产环境 Profile 集合。 */
    private static final Set<String> PROD_PROFILES = Set.of("prod", "production");

    /** 本地开发默认弱凭证黑名单（SIT / 生产环境严禁使用）。 */
    private static final Set<String> FORBIDDEN_DEFAULT_SECRETS = Set.of(
            AuthHeaderConstants.DEFAULT_JWT_SECRET,
            AuthHeaderConstants.DEFAULT_INTERNAL_AUTH_SECRET,
            "cudx-agent-platform-secret-key-2026-please-override-in-prod",
            "cudx-integration-secret-key-2026-please-override",
            "cudx-job-internal-token-2026",
            "cudx-quickstart-jwt-secret-key-2026-change-in-prod",
            "cudx-quickstart-internal-hmac-secret-2026-change-in-prod",
            "cudx-quickstart-integration-aes-key-2026-change-in-prod",
            "cudx-quickstart-job-token-2026-change-in-prod",
            "cudx_redis_local_2026",
            "cudx_redis_quickstart_2026",
            "cudx123456",
            "minioadmin"
    );

    /** 默认占位特征关键字（小写匹配，SIT / 生产环境严禁包含）。 */
    private static final List<String> PLACEHOLDER_MARKERS = List.of(
            "please-override",
            "change-in-prod",
            "quickstart",
            "请替换为"
    );

    /** 生产环境禁止登录的内置演示账号集合。 */
    public static final Set<String> DEMO_USERNAMES = Set.of("dev", "guest");

    /** 生产环境禁止使用的内置演示初始明文密码集合。 */
    public static final Set<String> DEMO_DEFAULT_PASSWORDS = Set.of("admin123", "dev123", "guest123");

    /** 私有构造器，禁止外部实例化 */
    private SecurityBaselineValidator() {
    }

    /**
     * 判断当前是否处于 SIT / 生产等严格安全校验环境。
     *
     * @param environment Spring 运行环境
     * @return 激活了 {@code sit}/{@code prod}/{@code production}/{@code staging} 返回 {@code true}
     */
    public static boolean isStrictEnvironment(Environment environment) {
        if (environment == null) {
            return false;
        }
        return Arrays.stream(environment.getActiveProfiles())
                .filter(p -> p != null && !p.isBlank())
                .map(p -> p.trim().toLowerCase(Locale.ROOT))
                .anyMatch(STRICT_PROFILES::contains);
    }

    /**
     * 判断当前是否处于生产环境（{@code prod} 或 {@code production}）。
     *
     * @param environment Spring 运行环境
     * @return 生产环境返回 {@code true}
     */
    public static boolean isProdEnvironment(Environment environment) {
        if (environment == null) {
            return false;
        }
        return Arrays.stream(environment.getActiveProfiles())
                .filter(p -> p != null && !p.isBlank())
                .map(p -> p.trim().toLowerCase(Locale.ROOT))
                .anyMatch(PROD_PROFILES::contains);
    }

    /**
     * 判断给定密钥或密码是否为空或命中默认弱凭证/占位值。
     *
     * @param value 待检测的密钥或密码值
     * @return 为空或为不安全的默认凭证返回 {@code true}
     */
    public static boolean isMissingOrDefaultSecret(String value) {
        if (value == null || value.isBlank()) {
            return true;
        }
        String trimmed = value.trim();
        if (FORBIDDEN_DEFAULT_SECRETS.contains(trimmed)) {
            return true;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        for (String marker : PLACEHOLDER_MARKERS) {
            if (lower.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 校验当前运行环境的安全基线配置；在 SIT 与生产环境下若缺少关键密钥或仍使用默认凭证则直接抛出异常拒绝启动。
     *
     * @param environment Spring 运行环境
     * @throws IllegalStateException SIT 或生产环境存在缺失/默认密钥配置时抛出
     */
    public static void validateOrThrow(Environment environment) {
        if (!isStrictEnvironment(environment)) {
            return;
        }
        List<String> violations = new ArrayList<>();
        String appName = environment.getProperty("spring.application.name", "");

        // 1. 服务间零信任 HMAC 签名密钥（所有微服务与网关通用必检）
        boolean internalAuthEnabled = environment.getProperty(
                "cudx.security.internal-auth.enabled", Boolean.class, Boolean.TRUE);
        if (internalAuthEnabled) {
            String internalSecret = environment.getProperty("cudx.security.internal-auth.secret");
            if (isMissingOrDefaultSecret(internalSecret)) {
                violations.add("cudx.security.internal-auth.secret (CUDX_INTERNAL_AUTH_SECRET)");
            }
        }

        // 2. JWT 签名密钥（网关、系统服务或显式配置了该属性的服务）
        if (environment.containsProperty("cudx.auth.jwt-secret")
                || "cudx-gateway".equals(appName)
                || "cudx-system-service".equals(appName)) {
            String jwtSecret = environment.getProperty("cudx.auth.jwt-secret");
            if (isMissingOrDefaultSecret(jwtSecret)) {
                violations.add("cudx.auth.jwt-secret (CUDX_JWT_SECRET)");
            }
        }

        // 3. 平台凭据加密主密钥（平台管理服务或显式配置了该属性的服务）
        if (environment.containsProperty("cudx.security.secret-master-key")
                || "cudx-platform-admin".equals(appName)) {
            String masterKey = environment.getProperty("cudx.security.secret-master-key");
            if (isMissingOrDefaultSecret(masterKey)) {
                violations.add("cudx.security.secret-master-key (CUDX_SECRET_MASTER_KEY)");
            }
        }

        // 4. 外部集成中心加密主密钥
        if (environment.containsProperty("cudx.integration.secret-key")
                || "cudx-integration-service".equals(appName)) {
            String integrationKey = environment.getProperty("cudx.integration.secret-key");
            if (isMissingOrDefaultSecret(integrationKey)) {
                violations.add("cudx.integration.secret-key (INTEGRATION_SECRET_KEY)");
            }
        }

        // 5. 定时任务内部调度令牌
        if (environment.containsProperty("cudx.job.executor.access-token")
                || "cudx-job-service".equals(appName)) {
            String jobToken = environment.getProperty("cudx.job.executor.access-token");
            if (isMissingOrDefaultSecret(jobToken)) {
                violations.add("cudx.job.executor.access-token (CUDX_JOB_ACCESS_TOKEN)");
            }
        }

        // 6. Redis 认证密码（凡配置了 Redis 主机的服务必须启用强密码）
        if (environment.containsProperty("spring.data.redis.host")) {
            String redisPassword = environment.getProperty("spring.data.redis.password");
            if (isMissingOrDefaultSecret(redisPassword)) {
                violations.add("spring.data.redis.password (REDIS_PASSWORD)");
            }
        }

        // 7. PostgreSQL 数据源密码（凡配置了数据源的服务禁止使用默认开发密码）
        if (environment.containsProperty("spring.datasource.url")) {
            String dbPassword = environment.getProperty("spring.datasource.password");
            if (isMissingOrDefaultSecret(dbPassword)) {
                violations.add("spring.datasource.password (POSTGRES_PASSWORD)");
            }
        }

        // 8. Nacos 认证密码（禁止默认 nacos 密码）
        if (environment.containsProperty("spring.cloud.nacos.server-addr")) {
            String nacosPassword = environment.getProperty("spring.cloud.nacos.password");
            if (nacosPassword == null || nacosPassword.isBlank()
                    || "nacos".equals(nacosPassword.trim())
                    || isMissingOrDefaultSecret(nacosPassword)) {
                violations.add("spring.cloud.nacos.password (NACOS_PASSWORD)");
            }
        }

        // 9. 对象存储密钥（文件服务或显式配置了 MinIO 密钥的服务）
        if (environment.containsProperty("cudx.file.minio.secret-key")) {
            String minioSecret = environment.getProperty("cudx.file.minio.secret-key");
            if (isMissingOrDefaultSecret(minioSecret)) {
                violations.add("cudx.file.minio.secret-key (MINIO_SECRET_KEY)");
            }
        }

        if (!violations.isEmpty()) {
            String envLabel = isProdEnvironment(environment) ? "生产环境 (prod)" : "SIT/预发环境";
            throw new IllegalStateException(
                    envLabel + " 启动安全基线校验失败：以下密钥或密码缺失/仍为默认值，系统已拒绝启动 -> "
                            + String.join(", ", violations));
        }
    }
}
