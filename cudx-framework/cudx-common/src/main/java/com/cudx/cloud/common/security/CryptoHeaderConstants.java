package com.cudx.cloud.common.security;

/**
 * 统一请求字段加解密协议头与密文前缀常量定义。
 */
public final class CryptoHeaderConstants {

    /** 前端声明待加密 JSON 字段路径列表的请求头（逗号分隔，支持点号嵌套路径如 {@code credentials.apiKey}）。 */
    public static final String HEADER_ENCRYPT_FIELDS = "X-Encrypt-Fields";

    /** 前端加密时使用的网关 RSA 公钥 ID（用于支持集群密钥轮换）。 */
    public static final String HEADER_ENCRYPT_KEY_ID = "X-Encrypt-Key-Id";

    /** 前端加密算法标识请求头（默认 {@code RSA-OAEP-256}）。 */
    public static final String HEADER_ENCRYPT_ALG = "X-Encrypt-Alg";

    /** 网关在密钥不匹配或解密失败时返回的提示响应头，前端收到后可自动刷新公钥并重试。 */
    public static final String HEADER_CRYPTO_KEY_INVALID = "X-Crypto-Key-Invalid";

    /** 默认非对称加密算法名称（与浏览器 Web Crypto API {@code RSA-OAEP} + {@code SHA-256} 对齐）。 */
    public static final String ALG_RSA_OAEP_256 = "RSA-OAEP-256";

    /** 通用密文统一前缀。 */
    public static final String CIPHER_PREFIX = "ENC:";

    /** 短文本直接 RSA-OAEP-256 加密前缀：{@code ENC:RSA:<base64>}。 */
    public static final String CIPHER_PREFIX_RSA = "ENC:RSA:";

    /** 长文本混合加密前缀：{@code ENC:HYBRID:<rsaEncryptedAesKeyB64>.<ivB64>.<aesGcmCipherB64>}。 */
    public static final String CIPHER_PREFIX_HYBRID = "ENC:HYBRID:";

    /** 网关集群共享传输加密 RSA 密钥对的默认 Redis Key。 */
    public static final String DEFAULT_REDIS_KEY = "cudx:gateway:crypto:rsa-primary";

    /** 私有构造器，禁止外部实例化 */
    private CryptoHeaderConstants() {
    }
}
