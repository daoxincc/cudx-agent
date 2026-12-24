package com.cudx.cloud.common.security;

import com.cudx.cloud.common.config.InternalAuthAutoConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SecurityBaselineValidator} 与 {@link InternalAuthAutoConfiguration} 环境安全基线单元测试。
 */
class SecurityBaselineValidatorTest {

    @Test
    @DisplayName("本地与开发环境允许使用默认凭证，启动安全校验放行")
    void localAndDevEnvironments_allowDefaultCredentials() {
        MockEnvironment localEnv = new MockEnvironment();
        localEnv.setActiveProfiles("local");
        localEnv.setProperty("spring.application.name", "cudx-gateway");
        localEnv.setProperty("cudx.auth.jwt-secret", AuthHeaderConstants.DEFAULT_JWT_SECRET);
        localEnv.setProperty("cudx.security.internal-auth.secret", AuthHeaderConstants.DEFAULT_INTERNAL_AUTH_SECRET);
        localEnv.setProperty("spring.data.redis.host", "localhost");
        localEnv.setProperty("spring.data.redis.password", "cudx_redis_local_2026");

        assertDoesNotThrow(() -> SecurityBaselineValidator.validateOrThrow(localEnv));

        MockEnvironment defaultEnv = new MockEnvironment();
        assertDoesNotThrow(() -> SecurityBaselineValidator.validateOrThrow(defaultEnv));
    }

    @Test
    @DisplayName("SIT 环境缺少密钥或仍使用默认开发密码时直接拒绝启动")
    void sitEnvironment_rejectsMissingOrDefaultSecrets() {
        MockEnvironment sitEnv = new MockEnvironment();
        sitEnv.setActiveProfiles("sit");
        sitEnv.setProperty("spring.application.name", "cudx-system-service");
        sitEnv.setProperty("cudx.auth.jwt-secret", AuthHeaderConstants.DEFAULT_JWT_SECRET);
        sitEnv.setProperty("spring.data.redis.host", "cudx-redis");
        sitEnv.setProperty("spring.data.redis.password", "cudx_redis_local_2026");
        sitEnv.setProperty("spring.datasource.url", "jdbc:postgresql://cudx-postgres:5432/cudx_agent");
        sitEnv.setProperty("spring.datasource.password", "cudx123456");

        IllegalStateException ex = assertThrows(
                IllegalStateException.class,
                () -> SecurityBaselineValidator.validateOrThrow(sitEnv));
        assertTrue(ex.getMessage().contains("CUDX_INTERNAL_AUTH_SECRET"));
        assertTrue(ex.getMessage().contains("CUDX_JWT_SECRET"));
        assertTrue(ex.getMessage().contains("REDIS_PASSWORD"));
        assertTrue(ex.getMessage().contains("POSTGRES_PASSWORD"));
    }

    @Test
    @DisplayName("生产环境使用 Quickstart 占位密钥或缺失平台加密主密钥时直接拒绝启动")
    void prodEnvironment_rejectsQuickstartOrMissingMasterKey() {
        MockEnvironment prodEnv = new MockEnvironment();
        prodEnv.setActiveProfiles("prod");
        prodEnv.setProperty("spring.application.name", "cudx-platform-admin");
        prodEnv.setProperty("cudx.security.internal-auth.secret", "cudx-quickstart-internal-hmac-secret-2026-change-in-prod");
        prodEnv.setProperty("spring.cloud.nacos.server-addr", "cudx-nacos:8848");
        prodEnv.setProperty("spring.cloud.nacos.password", "nacos");

        IllegalStateException ex = assertThrows(
                IllegalStateException.class,
                () -> SecurityBaselineValidator.validateOrThrow(prodEnv));
        assertTrue(ex.getMessage().contains("CUDX_INTERNAL_AUTH_SECRET"));
        assertTrue(ex.getMessage().contains("CUDX_SECRET_MASTER_KEY"));
        assertTrue(ex.getMessage().contains("NACOS_PASSWORD"));
    }

    @Test
    @DisplayName("SIT 与生产环境全部配置高强度随机密钥后正常启动放行")
    void strictEnvironment_passesWhenAllSecretsAreStrong() {
        MockEnvironment prodEnv = new MockEnvironment();
        prodEnv.setActiveProfiles("prod");
        prodEnv.setProperty("spring.application.name", "cudx-gateway");
        prodEnv.setProperty("cudx.security.internal-auth.secret", "s9V2kL8pQ4xR7mN1wZ6cB3fH5jT0yD9a");
        prodEnv.setProperty("cudx.auth.jwt-secret", "J7nP3vX9kR2mW6qL1tB8zF4cH0yD5sA2");
        prodEnv.setProperty("spring.data.redis.host", "cudx-redis");
        prodEnv.setProperty("spring.data.redis.password", "R4mK9xP2vL7nQ1wZ8cB5fH3jT6yD0sA9");
        prodEnv.setProperty("spring.cloud.nacos.server-addr", "cudx-nacos:8848");
        prodEnv.setProperty("spring.cloud.nacos.password", "N8pL2vX6kR4mW9qJ1tB7zF3cH5yD0sA4");

        assertDoesNotThrow(() -> SecurityBaselineValidator.validateOrThrow(prodEnv));
    }

    @Test
    @DisplayName("InternalAuthAutoConfiguration 在 SIT/prod 默认开启 fail-fast，使用默认密钥直接拒绝启动")
    void internalAuthAutoConfiguration_failsFastInSitAndProdByDefault() {
        InternalAuthAutoConfiguration config = new InternalAuthAutoConfiguration();
        InternalAuthProperties defaultProps = new InternalAuthProperties();

        MockEnvironment sitEnv = new MockEnvironment();
        sitEnv.setActiveProfiles("sit");
        assertThrows(IllegalStateException.class, () -> config.internalAuthSigner(defaultProps, sitEnv));

        MockEnvironment prodEnv = new MockEnvironment();
        prodEnv.setActiveProfiles("prod");
        assertThrows(IllegalStateException.class, () -> config.internalAuthSigner(defaultProps, prodEnv));

        MockEnvironment localEnv = new MockEnvironment();
        localEnv.setActiveProfiles("local");
        assertNotNull(config.internalAuthSigner(defaultProps, localEnv));
    }
}
