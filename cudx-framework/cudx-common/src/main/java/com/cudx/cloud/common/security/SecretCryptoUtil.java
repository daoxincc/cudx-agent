package com.cudx.cloud.common.security;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 敏感凭据静态加解密工具类（基于 AES-256-GCM）。
 * <p>
 * 密文统一附带版本前缀 {@value #PREFIX}，支持向后兼容历史明文数据的透明读取与渐进式加密落盘。
 */
public final class SecretCryptoUtil {

    /** 密文版本前缀，用于区分已加密密文与历史明文。 */
    public static final String PREFIX = "enc:v1:";

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int GCM_IV_LENGTH = 12;
    private static final int GCM_TAG_BIT_LENGTH = 128;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    /** 私有构造器，禁止外部实例化 */
    private SecretCryptoUtil() {
    }

    /**
     * 使用指定主密钥对明文进行 AES-256-GCM 加密。
     * <p>
     * 若入参为空白直接原样返回；若已包含 {@value #PREFIX} 前缀则避免重复加密。
     *
     * @param plaintext 待加密明文
     * @param masterKey 主密钥明文（经 SHA-256 派生为 256 位 AES 密钥）
     * @return 带版本前缀的 Base64 密文
     */
    public static String encrypt(String plaintext, String masterKey) {
        if (plaintext == null || plaintext.isBlank()) {
            return plaintext;
        }
        if (plaintext.startsWith(PREFIX)) {
            return plaintext;
        }
        try {
            byte[] iv = new byte[GCM_IV_LENGTH];
            SECURE_RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, deriveAesKey(masterKey), new GCMParameterSpec(GCM_TAG_BIT_LENGTH, iv));
            byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            ByteBuffer buffer = ByteBuffer.allocate(iv.length + encrypted.length);
            buffer.put(iv);
            buffer.put(encrypted);
            return PREFIX + Base64.getEncoder().encodeToString(buffer.array());
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("敏感凭据加密失败", ex);
        }
    }

    /**
     * 解密由 {@link #encrypt(String, String)} 生成的密文。
     * <p>
     * 若入参不包含 {@value #PREFIX} 前缀，视为历史明文直接返回，保证平滑升级兼容。
     *
     * @param ciphertext 密文（或历史明文）
     * @param masterKey  主密钥明文
     * @return 解密后的明文
     */
    public static String decrypt(String ciphertext, String masterKey) {
        if (ciphertext == null || ciphertext.isBlank() || !ciphertext.startsWith(PREFIX)) {
            return ciphertext;
        }
        try {
            byte[] combined = Base64.getDecoder().decode(ciphertext.substring(PREFIX.length()));
            if (combined.length <= GCM_IV_LENGTH) {
                throw new IllegalStateException("密文格式损坏：长度不足");
            }
            byte[] iv = new byte[GCM_IV_LENGTH];
            byte[] encrypted = new byte[combined.length - GCM_IV_LENGTH];
            System.arraycopy(combined, 0, iv, 0, GCM_IV_LENGTH);
            System.arraycopy(combined, GCM_IV_LENGTH, encrypted, 0, encrypted.length);

            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, deriveAesKey(masterKey), new GCMParameterSpec(GCM_TAG_BIT_LENGTH, iv));
            byte[] plainBytes = cipher.doFinal(encrypted);
            return new String(plainBytes, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException ex) {
            throw new IllegalStateException("敏感凭据解密失败，请检查加解密主密钥配置", ex);
        }
    }

    /**
     * 判断给定字符串是否已处于加密格式。
     *
     * @param value 待检测字符串
     * @return 已加密返回 {@code true}
     */
    public static boolean isEncrypted(String value) {
        return value != null && value.startsWith(PREFIX);
    }

    /**
     * 将任意长度主密钥字符串通过 SHA-256 派生为 256 位 AES 密钥。
     *
     * @param masterKey 主密钥字符串
     * @return AES 密钥规格对象
     */
    private static SecretKeySpec deriveAesKey(String masterKey) {
        if (masterKey == null || masterKey.isBlank()) {
            throw new IllegalStateException("未配置敏感凭据加解密主密钥");
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] keyBytes = digest.digest(masterKey.getBytes(StandardCharsets.UTF_8));
            return new SecretKeySpec(keyBytes, "AES");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("JVM 缺少 SHA-256 算法支持", ex);
        }
    }
}
