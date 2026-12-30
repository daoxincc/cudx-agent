package com.cudx.cloud.gateway.crypto;

import com.cudx.cloud.common.security.CryptoHeaderConstants;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 网关传输加密 RSA-2048 密钥对管理器：
 * <ol>
 *   <li>优先加载配置文件中静态注入的密钥对（适合 K8s Secret 场景）；</li>
 *   <li>未配置静态密钥时，通过 Redis {@code SETNX} 实现多实例网关集群共享同一 RSA-2048 密钥对；</li>
 *   <li>支持 {@code RSA-OAEP-256}（与浏览器 Web Crypto API 完全互通）及超长字段 {@code RSA-OAEP + AES-256-GCM} 混合解密。</li>
 * </ol>
 */
@Slf4j
@Component
public class GatewayRsaKeyManager {

    private static final String RSA_OAEP_TRANSFORMATION = "RSA/ECB/OAEPPadding";
    private static final String AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int GCM_TAG_BITS = 128;
    private static final Duration REDIS_TIMEOUT = Duration.ofSeconds(3);

    private final GatewayCryptoProperties properties;
    private final ReactiveStringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    private final AtomicReference<ManagedKeyPair> currentKeyPair = new AtomicReference<>();
    private final Map<String, ManagedKeyPair> keyCacheByKid = new ConcurrentHashMap<>();
    private final AtomicReference<Mono<ManagedKeyPair>> inFlightLoad = new AtomicReference<>();

    /**
     * 构造网关 RSA 密钥管理器。
     *
     * @param properties    网关加解密配置属性
     * @param redisTemplate 响应式 Redis 模板
     * @param objectMapper  Jackson 序列化器
     */
    public GatewayRsaKeyManager(
            GatewayCryptoProperties properties,
            ReactiveStringRedisTemplate redisTemplate,
            ObjectMapper objectMapper) {
        this.properties = properties;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * 获取当前对外发布的传输加密公钥信息。
     *
     * @return 公钥响应对象的响应式流
     */
    public Mono<CryptoPublicKeyResponse> getPublicKey() {
        return getActiveKeyPair().map(kp -> new CryptoPublicKeyResponse(
                kp.kid(),
                CryptoHeaderConstants.ALG_RSA_OAEP_256,
                kp.publicKeyBase64(),
                kp.publicKeyPem()
        ));
    }

    /**
     * 使用指定 {@code kid}（若未传则使用当前活跃密钥）对应的私钥解密单个密文值。
     *
     * @param cipherText 带 {@code ENC:RSA:} 或 {@code ENC:HYBRID:} 前缀的密文
     * @param kid        前端回传的公钥标识，可为空
     * @return 解密后的明文字符串
     */
    public Mono<String> decryptValue(String cipherText, String kid) {
        if (cipherText == null || !cipherText.startsWith(CryptoHeaderConstants.CIPHER_PREFIX)) {
            return Mono.justOrEmpty(cipherText);
        }
        return resolveKeyPair(kid).handle((kp, sink) -> {
            try {
                sink.next(decryptWithPrivateKey(cipherText, kp.privateKey()));
            } catch (Exception ex) {
                sink.error(new CryptoDecryptException("加密字段解密失败", ex));
            }
        });
    }

    /**
     * 按 {@code kid} 解析目标密钥对；若本地缓存未命中，尝试从 Redis 重新同步一次。
     *
     * @param kid 公钥标识
     * @return 匹配的密钥对
     */
    private Mono<ManagedKeyPair> resolveKeyPair(String kid) {
        if (kid != null && !kid.isBlank()) {
            ManagedKeyPair cached = keyCacheByKid.get(kid.trim());
            if (cached != null) {
                return Mono.just(cached);
            }
            return loadOrInitializeKeyPair(true).flatMap(active -> {
                ManagedKeyPair matched = keyCacheByKid.get(kid.trim());
                if (matched != null) {
                    return Mono.just(matched);
                }
                return Mono.error(new CryptoDecryptException("加密密钥已过期或不匹配，kid=" + kid, null));
            });
        }
        return getActiveKeyPair();
    }

    /**
     * 获取当前活跃 RSA 密钥对（优先读内存缓存，冷启动时单飞初始化）。
     *
     * @return 当前活跃密钥对
     */
    private Mono<ManagedKeyPair> getActiveKeyPair() {
        ManagedKeyPair existing = currentKeyPair.get();
        if (existing != null) {
            return Mono.just(existing);
        }
        return loadOrInitializeKeyPair(false);
    }

    /**
     * 单飞加载或初始化 RSA 密钥对（支持静态配置、Redis 集群共享、内存降级三级策略）。
     *
     * @param forceRefresh 是否强制刷新 Redis 中的最新密钥
     * @return 初始化完成后的活跃密钥对
     */
    private Mono<ManagedKeyPair> loadOrInitializeKeyPair(boolean forceRefresh) {
        if (!forceRefresh) {
            Mono<ManagedKeyPair> existing = inFlightLoad.get();
            if (existing != null) {
                return existing;
            }
        }
        Mono<ManagedKeyPair> loader = Mono.defer(this::doLoadOrInitialize)
                .doFinally(signal -> inFlightLoad.set(null))
                .cache();
        if (inFlightLoad.compareAndSet(null, loader) || forceRefresh) {
            return loader;
        }
        Mono<ManagedKeyPair> winner = inFlightLoad.get();
        return winner != null ? winner : loader;
    }

    /**
     * 执行密钥对实际加载逻辑。
     *
     * @return 活跃密钥对
     */
    private Mono<ManagedKeyPair> doLoadOrInitialize() {
        if (hasStaticKeyConfig()) {
            try {
                ManagedKeyPair staticPair = buildFromPem(
                        properties.getKidPrefix() + "static",
                        properties.getPublicKeyPem(),
                        properties.getPrivateKeyPem());
                registerKeyPair(staticPair);
                log.info("已加载静态网关传输加密 RSA 密钥对：kid={}", staticPair.kid());
                return Mono.just(staticPair);
            } catch (Exception ex) {
                return Mono.error(new IllegalStateException("静态配置 cudx.crypto RSA 密钥解析失败", ex));
            }
        }

        String redisKey = properties.getRedisKey();
        return redisTemplate.opsForValue().get(redisKey)
                .timeout(REDIS_TIMEOUT)
                .flatMap(this::parseStoredKeyPair)
                .switchIfEmpty(Mono.defer(() -> generateAndShareViaRedis(redisKey)))
                .onErrorResume(ex -> {
                    log.warn("加载网关 RSA 密钥对时 Redis 不可用，已回退至本地内存密钥对：{}",
                            ex.getMessage());
                    ManagedKeyPair fallback = currentKeyPair.get();
                    if (fallback != null) {
                        return Mono.just(fallback);
                    }
                    ManagedKeyPair generated = generateNewKeyPair();
                    registerKeyPair(generated);
                    return Mono.just(generated);
                })
                .doOnNext(this::registerKeyPair);
    }

    /**
     * 新建 RSA-2048 密钥对并通过 Redis {@code setIfAbsent} 实现多实例集群一致共享。
     *
     * @param redisKey Redis 存储键
     * @return 最终生效的密钥对
     */
    private Mono<ManagedKeyPair> generateAndShareViaRedis(String redisKey) {
        ManagedKeyPair candidate = generateNewKeyPair();
        String serialized;
        try {
            serialized = objectMapper.writeValueAsString(new StoredKeyPayload(
                    candidate.kid(),
                    candidate.publicKeyBase64(),
                    candidate.privateKeyBase64()));
        } catch (Exception ex) {
            return Mono.error(ex);
        }
        return redisTemplate.opsForValue().setIfAbsent(redisKey, serialized)
                .timeout(REDIS_TIMEOUT)
                .flatMap(acquired -> {
                    if (Boolean.TRUE.equals(acquired)) {
                        log.info("已生成网关传输加密 RSA-2048 密钥对并持久化至 Redis：kid={}",
                                candidate.kid());
                        return Mono.just(candidate);
                    }
                    // 并发启动时其他实例已抢先写入，回读集群共享密钥
                    return redisTemplate.opsForValue().get(redisKey)
                            .timeout(REDIS_TIMEOUT)
                            .flatMap(this::parseStoredKeyPair)
                            .switchIfEmpty(Mono.just(candidate));
                });
    }

    /**
     * 解析 Redis 中持久化的密钥 JSON 载荷。
     *
     * @param json 序列化的密钥 JSON
     * @return 还原后的密钥对
     */
    private Mono<ManagedKeyPair> parseStoredKeyPair(String json) {
        try {
            StoredKeyPayload payload = objectMapper.readValue(json, StoredKeyPayload.class);
            if (payload == null || payload.kid() == null || payload.publicKey() == null || payload.privateKey() == null) {
                return Mono.empty();
            }
            ManagedKeyPair pair = buildFromBase64(payload.kid(), payload.publicKey(), payload.privateKey());
            log.info("已从 Redis 加载共享网关传输加密 RSA-2048 密钥对：kid={}", pair.kid());
            return Mono.just(pair);
        } catch (Exception ex) {
            log.warn("解析 Redis 中存储的网关 RSA 密钥对失败：{}", ex.getMessage());
            return Mono.empty();
        }
    }

    /**
     * 使用指定私钥解密短文本（RSA-OAEP-256）或长文本（RSA-OAEP-256 + AES-256-GCM 混合密文）。
     *
     * @param cipherText 带协议前缀的密文
     * @param privateKey RSA 私钥
     * @return 解密后的明文字符串
     * @throws Exception 解密异常
     */
    private String decryptWithPrivateKey(String cipherText, PrivateKey privateKey) throws Exception {
        if (cipherText.startsWith(CryptoHeaderConstants.CIPHER_PREFIX_RSA)) {
            byte[] encrypted = Base64.getDecoder().decode(
                    cipherText.substring(CryptoHeaderConstants.CIPHER_PREFIX_RSA.length()));
            byte[] plain = rsaOaepDecrypt(encrypted, privateKey);
            return new String(plain, StandardCharsets.UTF_8);
        }
        if (cipherText.startsWith(CryptoHeaderConstants.CIPHER_PREFIX_HYBRID)) {
            String body = cipherText.substring(CryptoHeaderConstants.CIPHER_PREFIX_HYBRID.length());
            String[] parts = body.split("\\.");
            if (parts.length != 3) {
                throw new IllegalArgumentException("混合密文格式非法");
            }
            byte[] aesKeyBytes = rsaOaepDecrypt(Base64.getDecoder().decode(parts[0]), privateKey);
            byte[] iv = Base64.getDecoder().decode(parts[1]);
            byte[] aesCipherBytes = Base64.getDecoder().decode(parts[2]);

            Cipher aesCipher = Cipher.getInstance(AES_GCM_TRANSFORMATION);
            aesCipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(aesKeyBytes, "AES"), new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] plain = aesCipher.doFinal(aesCipherBytes);
            return new String(plain, StandardCharsets.UTF_8);
        }
        throw new IllegalArgumentException("不支持的密文前缀格式");
    }

    /**
     * 执行与浏览器 Web Crypto API ({@code RSA-OAEP} + {@code SHA-256}) 完全兼容的 RSA-OAEP 解密。
     * 注意：必须显式指定 {@code MGF1ParameterSpec.SHA256}，不能依赖 JDK 默认的 SHA-1 MGF1。
     *
     * @param encryptedBytes 密文字节
     * @param privateKey     RSA 私钥
     * @return 明文字节
     * @throws Exception 解密异常
     */
    private byte[] rsaOaepDecrypt(byte[] encryptedBytes, PrivateKey privateKey) throws Exception {
        OAEPParameterSpec oaepParams = new OAEPParameterSpec(
                "SHA-256",
                "MGF1",
                MGF1ParameterSpec.SHA256,
                PSource.PSpecified.DEFAULT);
        Cipher cipher = Cipher.getInstance(RSA_OAEP_TRANSFORMATION);
        cipher.init(Cipher.DECRYPT_MODE, privateKey, oaepParams);
        return cipher.doFinal(encryptedBytes);
    }

    /**
     * 生成新的 RSA-2048 密钥对。
     *
     * @return 新生成的密钥对对象
     */
    private ManagedKeyPair generateNewKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            KeyPair keyPair = generator.generateKeyPair();
            String kid = properties.getKidPrefix() + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            String pubB64 = Base64.getEncoder().encodeToString(keyPair.getPublic().getEncoded());
            String priB64 = Base64.getEncoder().encodeToString(keyPair.getPrivate().getEncoded());
            return new ManagedKeyPair(kid, keyPair.getPublic(), keyPair.getPrivate(), pubB64, priB64, toPublicPem(pubB64));
        } catch (Exception ex) {
            throw new IllegalStateException("生成网关 RSA-2048 密钥对失败", ex);
        }
    }

    /**
     * 从 PEM 文本解析构建受管 RSA 密钥对。
     *
     * @param kid           密钥标识
     * @param publicKeyPem  PEM 格式公钥
     * @param privateKeyPem PEM 格式私钥
     * @return 受管密钥对对象
     * @throws Exception 密钥解析异常
     */
    private ManagedKeyPair buildFromPem(String kid, String publicKeyPem, String privateKeyPem) throws Exception {
        String pubB64 = stripPem(publicKeyPem);
        String priB64 = stripPem(privateKeyPem);
        return buildFromBase64(kid, pubB64, priB64);
    }

    /**
     * 从 Base64 编码的 X.509 公钥与 PKCS#8 私钥构建受管 RSA 密钥对。
     *
     * @param kid    密钥标识
     * @param pubB64 Base64 编码公钥
     * @param priB64 Base64 编码私钥
     * @return 受管密钥对对象
     * @throws Exception 密钥解析异常
     */
    private ManagedKeyPair buildFromBase64(String kid, String pubB64, String priB64) throws Exception {
        KeyFactory factory = KeyFactory.getInstance("RSA");
        PublicKey publicKey = factory.generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(pubB64)));
        PrivateKey privateKey = factory.generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(priB64)));
        return new ManagedKeyPair(kid, publicKey, privateKey, pubB64, priB64, toPublicPem(pubB64));
    }

    /**
     * 将密钥对注册为当前生效密钥并写入本地 kid 缓存。
     *
     * @param pair 受管密钥对
     */
    private void registerKeyPair(ManagedKeyPair pair) {
        currentKeyPair.set(pair);
        keyCacheByKid.put(pair.kid(), pair);
    }

    /**
     * 判断配置中是否同时提供了静态公钥与私钥 PEM。
     *
     * @return 静态密钥配置完整返回 {@code true}
     */
    private boolean hasStaticKeyConfig() {
        return properties.getPublicKeyPem() != null && !properties.getPublicKeyPem().isBlank()
                && properties.getPrivateKeyPem() != null && !properties.getPrivateKeyPem().isBlank();
    }

    /**
     * 剥离 PEM 文本的头尾标记与空白字符，提取纯 Base64 串。
     *
     * @param pem 原始 PEM 字符串
     * @return 纯 Base64 字符串
     */
    private String stripPem(String pem) {
        return pem.replaceAll("-----BEGIN [^-]+-----", "")
                .replaceAll("-----END [^-]+-----", "")
                .replaceAll("\\s+", "");
    }

    /**
     * 将 Base64 公钥内容按每行 64 字符折行并封装为标准 PEM 格式。
     *
     * @param base64 Base64 编码公钥
     * @return PEM 格式公钥文本
     */
    private String toPublicPem(String base64) {
        StringBuilder sb = new StringBuilder("-----BEGIN PUBLIC KEY-----\n");
        for (int i = 0; i < base64.length(); i += 64) {
            sb.append(base64, i, Math.min(i + 64, base64.length())).append('\n');
        }
        sb.append("-----END PUBLIC KEY-----");
        return sb.toString();
    }

    private record ManagedKeyPair(
            String kid,
            PublicKey publicKey,
            PrivateKey privateKey,
            String publicKeyBase64,
            String privateKeyBase64,
            String publicKeyPem
    ) {
    }

    private record StoredKeyPayload(String kid, String publicKey, String privateKey) {
    }

    /**
     * 字段解密失败异常（用于触发 400 响应并携带 {@code X-Crypto-Key-Invalid: true}）。
     */
    public static class CryptoDecryptException extends RuntimeException {
        /**
         * 构造解密失败异常。
         *
         * @param message 错误说明
         * @param cause   根因异常
         */
        public CryptoDecryptException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
