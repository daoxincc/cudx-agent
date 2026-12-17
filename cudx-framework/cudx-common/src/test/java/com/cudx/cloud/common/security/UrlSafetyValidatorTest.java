package com.cudx.cloud.common.security;

import com.cudx.cloud.common.exception.BusinessException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * {@link UrlSafetyValidator} SSRF 防护校验单元测试。
 */
class UrlSafetyValidatorTest {

    @Test
    void shouldRejectNonHttpSchemes() {
        assertThrows(BusinessException.class, () -> UrlSafetyValidator.validateExternalUrl("file:///etc/passwd"));
        assertThrows(BusinessException.class, () -> UrlSafetyValidator.validateExternalUrl("ftp://example.com/a.txt"));
        assertThrows(BusinessException.class, () -> UrlSafetyValidator.validateControlledEndpointUrl("gopher://127.0.0.1:6379"));
    }

    @Test
    void shouldRejectLoopbackPrivateAndMetadataUrlsInExternalMode() {
        assertThrows(BusinessException.class, () -> UrlSafetyValidator.validateExternalUrl("http://127.0.0.1:8848/nacos"));
        assertThrows(BusinessException.class, () -> UrlSafetyValidator.validateExternalUrl("http://localhost:8091/api/v1/models"));
        assertThrows(BusinessException.class, () -> UrlSafetyValidator.validateExternalUrl("http://10.0.0.1/internal"));
        assertThrows(BusinessException.class, () -> UrlSafetyValidator.validateExternalUrl("http://192.168.1.10:8080"));
        assertThrows(BusinessException.class, () -> UrlSafetyValidator.validateExternalUrl("http://169.254.169.254/latest/meta-data/"));
        assertThrows(BusinessException.class, () -> UrlSafetyValidator.validateExternalUrl("http://user:pass@8.8.8.8/"));
    }

    @Test
    void shouldAllowLocalEndpointButRejectMetadataInControlledMode() {
        assertEquals("http://127.0.0.1:11434",
                UrlSafetyValidator.validateControlledEndpointUrl("http://127.0.0.1:11434").toString());
        assertThrows(BusinessException.class,
                () -> UrlSafetyValidator.validateControlledEndpointUrl("http://169.254.169.254/latest/meta-data/"));
    }
}
