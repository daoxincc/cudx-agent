package com.cudx.cloud.gateway.crypto;

import com.cudx.cloud.common.security.CryptoHeaderConstants;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.ReactiveValueOperations;
import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * {@link GatewayRsaKeyManager} RSA-OAEP-256 与 AES-GCM 混合加解密及 Redis 共享密钥单元测试。
 */
@ExtendWith(MockitoExtension.class)
class GatewayRsaKeyManagerTest {

    @Mock
    private ReactiveStringRedisTemplate redisTemplate;

    @Mock
    private ReactiveValueOperations<String, String> valueOps;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void decryptValue_supportsRsaOaepAndHybridAesGcmAndPlainPassthrough() throws Exception {
        GatewayCryptoProperties props = new GatewayCryptoProperties();
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.get(props.getRedisKey())).thenReturn(Mono.empty());
        when(valueOps.setIfAbsent(eq(props.getRedisKey()), anyString())).thenReturn(Mono.just(true));

        GatewayRsaKeyManager manager = new GatewayRsaKeyManager(props, redisTemplate, objectMapper);

        CryptoPublicKeyResponse pubResp = manager.getPublicKey().block();
        assertNotNull(pubResp);
        assertEquals(CryptoHeaderConstants.ALG_RSA_OAEP_256, pubResp.algorithm());
        assertTrue(pubResp.publicKeyPem().contains("BEGIN PUBLIC KEY"));

        // 明文直接透传
        assertEquals("plain-text", manager.decryptValue("plain-text", pubResp.kid()).block());

        // 1) 短文本 RSA-OAEP-SHA256 加密并由网关私钥解密
        PublicKey publicKey = KeyFactory.getInstance("RSA")
                .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(pubResp.publicKey())));
        String rsaCipher = CryptoHeaderConstants.CIPHER_PREFIX_RSA + encryptRsaOaep("Admin@2026!", publicKey);
        assertEquals("Admin@2026!", manager.decryptValue(rsaCipher, pubResp.kid()).block());

        // 2) 长文本 RSA-OAEP + AES-256-GCM 混合加密并解密
        String longPlain = "超长敏感业务内容-".repeat(40);
        String hybridCipher = encryptHybrid(longPlain, publicKey);
        assertEquals(longPlain, manager.decryptValue(hybridCipher, null).block());

        // 3) 未知 kid 刷新后依然不匹配则抛解密异常
        assertThrows(GatewayRsaKeyManager.CryptoDecryptException.class,
                () -> manager.decryptValue(rsaCipher, "unknown-kid").block());
    }

    @Test
    void getPublicKey_fallsBackToInMemoryKeyWhenRedisUnavailable() {
        GatewayCryptoProperties props = new GatewayCryptoProperties();
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.get(props.getRedisKey())).thenReturn(Mono.error(new RuntimeException("redis offline")));

        GatewayRsaKeyManager manager = new GatewayRsaKeyManager(props, redisTemplate, objectMapper);
        CryptoPublicKeyResponse pubResp = manager.getPublicKey().block();

        assertNotNull(pubResp);
        assertNotNull(pubResp.kid());
        assertNotNull(pubResp.publicKey());
    }

    private String encryptRsaOaep(String plain, PublicKey publicKey) throws Exception {
        OAEPParameterSpec oaepParams = new OAEPParameterSpec(
                "SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT);
        Cipher cipher = Cipher.getInstance("RSA/ECB/OAEPPadding");
        cipher.init(Cipher.ENCRYPT_MODE, publicKey, oaepParams);
        return Base64.getEncoder().encodeToString(cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8)));
    }

    private String encryptHybrid(String plain, PublicKey publicKey) throws Exception {
        KeyGenerator keyGen = KeyGenerator.getInstance("AES");
        keyGen.init(256);
        SecretKey aesKey = keyGen.generateKey();
        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(iv);

        Cipher aesCipher = Cipher.getInstance("AES/GCM/NoPadding");
        aesCipher.init(Cipher.ENCRYPT_MODE, aesKey, new GCMParameterSpec(128, iv));
        byte[] cipherBytes = aesCipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));

        OAEPParameterSpec oaepParams = new OAEPParameterSpec(
                "SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT);
        Cipher rsaCipher = Cipher.getInstance("RSA/ECB/OAEPPadding");
        rsaCipher.init(Cipher.ENCRYPT_MODE, publicKey, oaepParams);
        byte[] encKey = rsaCipher.doFinal(aesKey.getEncoded());

        return CryptoHeaderConstants.CIPHER_PREFIX_HYBRID
                + Base64.getEncoder().encodeToString(encKey) + "."
                + Base64.getEncoder().encodeToString(iv) + "."
                + Base64.getEncoder().encodeToString(cipherBytes);
    }
}
