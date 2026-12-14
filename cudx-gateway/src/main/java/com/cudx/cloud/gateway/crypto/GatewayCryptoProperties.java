package com.cudx.cloud.gateway.crypto;

import com.cudx.cloud.common.security.CryptoHeaderConstants;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 网关传输层字段级加解密配置属性。
 */
@Data
@ConfigurationProperties(prefix = "cudx.crypto")
public class GatewayCryptoProperties {

    /** 是否启用网关自动解密过滤器（默认开启）。 */
    private boolean enabled = true;

    /** Redis 集群共享 RSA 密钥对存储键。 */
    private String redisKey = CryptoHeaderConstants.DEFAULT_REDIS_KEY;

    /** 自动生成密钥的 kid 前缀。 */
    private String kidPrefix = "cudx-gw-rsa-";

    /** 允许读取并解密的最大 JSON 请求体字节数（默认 1MB，防止大报文 OOM）。 */
    private int maxBodyBytes = 1024 * 1024;

    /** 可选静态配置的 X.509 公钥 Base64/PEM（配置后优先于 Redis 自动生成密钥）。 */
    private String publicKeyPem;

    /** 可选静态配置的 PKCS#8 私钥 Base64/PEM（需与 {@code publicKeyPem} 成对配置）。 */
    private String privateKeyPem;
}
