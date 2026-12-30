package com.cudx.cloud.auth.security;

import com.cudx.cloud.common.security.OAuth2SessionConstants;
import com.cudx.cloud.common.util.UuidV7Util;
import com.nimbusds.jose.jwk.RSAKey;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;

/**
 * RS256 非对称签名密钥管理器。
 * <p>
 * 优先从 Redis 读取已持久化的 RSA JWK（保证服务重启与多实例集群共享同一套签名密钥与 {@code kid}），
 * 首次启动时自动生成 2048 位 RSA 密钥对并写入 Redis；Redis 暂不可用时安全降级为内存密钥对。
 */
@Slf4j
@Component
public class RsaKeyManager {

    private final RSAKey rsaKey;

    /**
     * 初始化并加载主 RS256 签名密钥对。
     *
     * @param redisTemplate 字符串 Redis 模板
     */
    public RsaKeyManager(StringRedisTemplate redisTemplate) {
        this.rsaKey = loadOrCreateRsaKey(redisTemplate);
    }

    /**
     * 获取当前生效的 RS256 {@link RSAKey}。
     *
     * @return RSA JWK 密钥对象
     */
    public RSAKey getRsaKey() {
        return rsaKey;
    }

    /**
     * 从 Redis 加载已有 RSA JWK，若不存在则原子写入新生成的 2048 位密钥对。
     *
     * @param redisTemplate 字符串 Redis 模板
     * @return 加载或新建的 RSA JWK
     */
    private RSAKey loadOrCreateRsaKey(StringRedisTemplate redisTemplate) {
        try {
            String cached = redisTemplate.opsForValue().get(OAuth2SessionConstants.REDIS_RSA_JWK_KEY);
            if (cached != null && !cached.isBlank()) {
                RSAKey parsed = RSAKey.parse(cached);
                log.info("已从 Redis 加载 OAuth2 RS256 JWK 密钥: kid={}", parsed.getKeyID());
                return parsed;
            }
            // 多实例并发启动时通过 SETNX 抢占写入共享密钥，未抢到者回读集群已有密钥保证 kid 一致
            RSAKey generated = generateRsaKey();
            Boolean acquired = redisTemplate.opsForValue()
                    .setIfAbsent(OAuth2SessionConstants.REDIS_RSA_JWK_KEY, generated.toJSONString());
            if (Boolean.TRUE.equals(acquired)) {
                log.info("已生成并持久化新的 OAuth2 RS256 JWK 密钥至 Redis: kid={}", generated.getKeyID());
                return generated;
            }
            String existing = redisTemplate.opsForValue().get(OAuth2SessionConstants.REDIS_RSA_JWK_KEY);
            if (existing != null && !existing.isBlank()) {
                return RSAKey.parse(existing);
            }
            return generated;
        } catch (Exception ex) {
            log.warn("从 Redis 加载或持久化 OAuth2 RS256 JWK 密钥失败，已降级为内存密钥: reason={}", ex.getMessage());
            return generateRsaKey();
        }
    }

    /**
     * 生成 2048 位 RSA 密钥对并构造 Nimbus {@link RSAKey}。
     *
     * @return 新生成的 RSA JWK
     */
    private RSAKey generateRsaKey() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            KeyPair keyPair = generator.generateKeyPair();
            RSAPublicKey publicKey = (RSAPublicKey) keyPair.getPublic();
            RSAPrivateKey privateKey = (RSAPrivateKey) keyPair.getPrivate();
            return new RSAKey.Builder(publicKey)
                    .privateKey(privateKey)
                    .keyID("cudx-rsa-" + UuidV7Util.nextId())
                    .build();
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to generate RSA key pair for OAuth2", ex);
        }
    }
}
