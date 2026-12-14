package com.cudx.cloud.common.security;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 基于 PBKDF2WithHmacSHA256 的密码哈希与恒定时间校验工具（零第三方依赖）。
 * <p>
 * 供 {@code cudx-system-service} 与 {@code cudx-auth-service} 共享使用。
 */
public final class PasswordHashUtil {

    private static final String ALGORITHM = "PBKDF2WithHmacSHA256";
    private static final int ITERATIONS = 100_000;
    private static final int SALT_BYTES = 16;
    private static final int KEY_LENGTH_BITS = 256;
    private static final SecureRandom RANDOM = new SecureRandom();

    /**
     * 私有构造方法，禁止外部实例化工具类。
     */
    private PasswordHashUtil() {
    }

    /**
     * 对明文密码生成带随机盐的 PBKDF2 哈希存储串。
     *
     * @param rawPassword 明文密码
     * @return 格式为 {@code pbkdf2$迭代次数$Base64盐$Base64哈希} 的密码哈希串
     */
    public static String hash(String rawPassword) {
        if (rawPassword == null || rawPassword.isEmpty()) {
            throw new IllegalArgumentException("密码不能为空");
        }
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        byte[] derived = pbkdf2(rawPassword.toCharArray(), salt, ITERATIONS, KEY_LENGTH_BITS);
        return "pbkdf2$" + ITERATIONS + "$"
                + Base64.getEncoder().encodeToString(salt) + "$"
                + Base64.getEncoder().encodeToString(derived);
    }

    /**
     * 使用恒定时间比较校验明文密码与已存储的 PBKDF2 哈希串是否匹配。
     *
     * @param rawPassword 待校验的明文密码
     * @param storedHash  数据库存储的哈希串
     * @return 匹配返回 {@code true}，否则返回 {@code false}
     */
    public static boolean matches(String rawPassword, String storedHash) {
        if (rawPassword == null || storedHash == null || storedHash.isBlank()) {
            return false;
        }
        String[] parts = storedHash.split("\\$");
        if (parts.length != 4 || !"pbkdf2".equals(parts[0])) {
            return false;
        }
        try {
            int iterations = Integer.parseInt(parts[1]);
            byte[] salt = Base64.getDecoder().decode(parts[2]);
            byte[] expected = Base64.getDecoder().decode(parts[3]);
            byte[] actual = pbkdf2(rawPassword.toCharArray(), salt, iterations, expected.length * 8);
            return MessageDigest.isEqual(expected, actual);
        } catch (Exception ex) {
            return false;
        }
    }

    /**
     * 执行 PBKDF2WithHmacSHA256 密钥派生计算。
     *
     * @param password      密码字符数组
     * @param salt          随机盐字节数组
     * @param iterations    迭代次数
     * @param keyLengthBits 派生密钥位长
     * @return 派生后的哈希字节数组
     */
    private static byte[] pbkdf2(char[] password, byte[] salt, int iterations, int keyLengthBits) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, keyLengthBits);
            SecretKeyFactory skf = SecretKeyFactory.getInstance(ALGORITHM);
            return skf.generateSecret(spec).getEncoded();
        } catch (Exception ex) {
            throw new IllegalStateException("PBKDF2 hashing failed", ex);
        }
    }
}
