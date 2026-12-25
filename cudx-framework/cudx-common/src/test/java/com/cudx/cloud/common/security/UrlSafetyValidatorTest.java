package com.cudx.cloud.common.security;

import com.cudx.cloud.common.exception.BusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * {@link UrlSafetyValidator} SSRF 防护与 DNS 解析绑定单元测试。
 */
class UrlSafetyValidatorTest {

    @Test
    @DisplayName("拒绝非 http/https 协议与非法端口")
    void shouldRejectNonHttpSchemesAndInvalidPorts() {
        assertThrows(BusinessException.class, () -> UrlSafetyValidator.validateExternalUrl("file:///etc/passwd"));
        assertThrows(BusinessException.class, () -> UrlSafetyValidator.validateExternalUrl("ftp://example.com/a.txt"));
        assertThrows(BusinessException.class, () -> UrlSafetyValidator.validateControlledEndpointUrl("gopher://127.0.0.1:6379"));
        assertThrows(BusinessException.class, () -> UrlSafetyValidator.validateControlledEndpointUrl("http://127.0.0.1:0/test"));
    }

    @Test
    @DisplayName("严格公网模式拦截回环、私有、CGNAT、测试保留段、云元数据及 FQDN 末尾点绕过")
    void shouldRejectLoopbackPrivateAndMetadataUrlsInExternalMode() {
        assertThrows(BusinessException.class, () -> UrlSafetyValidator.validateExternalUrl("http://127.0.0.1:8848/nacos"));
        assertThrows(BusinessException.class, () -> UrlSafetyValidator.validateExternalUrl("http://localhost:8091/api/v1/models"));
        assertThrows(BusinessException.class, () -> UrlSafetyValidator.validateExternalUrl("http://localhost.:8091/api/v1/models"));
        assertThrows(BusinessException.class, () -> UrlSafetyValidator.validateExternalUrl("http://10.0.0.1/internal"));
        assertThrows(BusinessException.class, () -> UrlSafetyValidator.validateExternalUrl("http://192.168.1.10:8080"));
        assertThrows(BusinessException.class, () -> UrlSafetyValidator.validateExternalUrl("http://100.64.0.1/cgnat"));
        assertThrows(BusinessException.class, () -> UrlSafetyValidator.validateExternalUrl("http://169.254.169.254/latest/meta-data/"));
        assertThrows(BusinessException.class, () -> UrlSafetyValidator.validateExternalUrl("http://192.0.2.1/test-net"));
        assertThrows(BusinessException.class, () -> UrlSafetyValidator.validateExternalUrl("http://198.18.0.1/benchmark"));
        assertThrows(BusinessException.class, () -> UrlSafetyValidator.validateExternalUrl("http://user:pass@8.8.8.8/"));
        assertThrows(BusinessException.class, () -> UrlSafetyValidator.validateExternalUrl("http://[fc00::1]/ula"));
        assertThrows(BusinessException.class, () -> UrlSafetyValidator.validateExternalUrl("http://[64:ff9b::127.0.0.1]/nat64"));
    }

    @Test
    @DisplayName("受控模式允许本地/内网端点，但严格拦截所有云元数据、0.0.0.0/8 与广播地址")
    void shouldAllowLocalEndpointButRejectMetadataInControlledMode() {
        assertEquals("http://127.0.0.1:11434",
                UrlSafetyValidator.validateControlledEndpointUrl("http://127.0.0.1:11434").toString());
        assertThrows(BusinessException.class,
                () -> UrlSafetyValidator.validateControlledEndpointUrl("http://169.254.169.254/latest/meta-data/"));
        assertThrows(BusinessException.class,
                () -> UrlSafetyValidator.validateControlledEndpointUrl("http://100.100.100.200/latest/meta-data/"));
        assertThrows(BusinessException.class,
                () -> UrlSafetyValidator.validateControlledEndpointUrl("http://[fd00:ec2::254]/latest/meta-data/"));
        assertThrows(BusinessException.class,
                () -> UrlSafetyValidator.validateControlledEndpointUrl("http://metadata.google.internal./computeMetadata/v1/"));
        assertThrows(BusinessException.class,
                () -> UrlSafetyValidator.validateControlledEndpointUrl("http://0.0.0.1/this-net"));
        assertThrows(BusinessException.class,
                () -> UrlSafetyValidator.validateControlledEndpointUrl("http://255.255.255.255/broadcast"));
    }

    @Test
    @DisplayName("多 A 记录混合解析包含内网 IP 时整条拒绝，全为公网 IP 时返回绑定解析结果")
    void resolveExternalUrl_validatesAllResolvedAddressesAndPinsResult() throws Exception {
        InetAddress publicIp = InetAddress.getByAddress("api.example.com", new byte[]{93, (byte) 184, (byte) 216, 34});
        InetAddress privateIp = InetAddress.getByAddress("api.example.com", new byte[]{10, 0, 0, 8});

        // 混合返回公网 + 内网 IP 必须整体拒绝
        assertThrows(BusinessException.class, () -> UrlSafetyValidator.resolveExternalUrl(
                "https://api.example.com/v1/data",
                host -> new InetAddress[]{publicIp, privateIp}
        ));

        // 全部为公网 IP 时返回归一化主机名与已校验 IP 列表
        UrlSafetyValidator.ValidatedTarget target = UrlSafetyValidator.resolveExternalUrl(
                "https://API.Example.com./v1/data",
                host -> new InetAddress[]{publicIp}
        );
        assertEquals("api.example.com", target.host());
        assertEquals(1, target.addresses().size());
        assertEquals(publicIp, target.addresses().getFirst());
    }
}
