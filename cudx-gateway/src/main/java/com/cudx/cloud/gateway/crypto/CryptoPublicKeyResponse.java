package com.cudx.cloud.gateway.crypto;

/**
 * 网关向前端下发的传输加密公钥响应对象。
 *
 * @param kid          公钥唯一标识，前端加密后通过 {@code X-Encrypt-Key-Id} 回传
 * @param algorithm    加密算法名称（默认 {@code RSA-OAEP-256}）
 * @param publicKey    X.509 SPKI 公钥纯 Base64 字符串（可直接被 Web Crypto API 导入）
 * @param publicKeyPem 标准 PEM 格式公钥文本（兼容通用 RSA 客户端）
 */
public record CryptoPublicKeyResponse(
        String kid,
        String algorithm,
        String publicKey,
        String publicKeyPem
) {
}
