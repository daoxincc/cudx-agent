package com.cudx.cloud.auth.security;

import com.cudx.cloud.common.security.PasswordHashUtil;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * CUDX 统一密码编码器：
 * <ul>
 *   <li>支持系统用户表现有的 {@code pbkdf2$...} 哈希格式（{@link PasswordHashUtil}）；</li>
 *   <li>支持 OAuth2 客户端元数据使用的 {@code {noop}} 与 {@code {bcrypt}} 前缀格式。</li>
 * </ul>
 */
@Component
public class CudxPasswordEncoder implements PasswordEncoder {

    private static final String NOOP_PREFIX = "{noop}";
    private static final String BCRYPT_PREFIX = "{bcrypt}";
    private final BCryptPasswordEncoder bcryptEncoder = new BCryptPasswordEncoder();

    /**
     * 对明文密码执行 PBKDF2WithHmacSHA256 哈希。
     *
     * @param rawPassword 明文密码
     * @return PBKDF2 哈希串
     */
    @Override
    public String encode(CharSequence rawPassword) {
        return PasswordHashUtil.hash(rawPassword.toString());
    }

    /**
     * 校验明文密码与已存储密文是否匹配。
     *
     * @param rawPassword     明文密码
     * @param encodedPassword 数据库或客户端存储的密文
     * @return 匹配返回 {@code true}
     */
    @Override
    public boolean matches(CharSequence rawPassword, String encodedPassword) {
        if (rawPassword == null || encodedPassword == null || encodedPassword.isBlank()) {
            return false;
        }
        String raw = rawPassword.toString();
        if (encodedPassword.startsWith("pbkdf2$")) {
            return PasswordHashUtil.matches(raw, encodedPassword);
        }
        if (encodedPassword.startsWith(NOOP_PREFIX)) {
            return encodedPassword.substring(NOOP_PREFIX.length()).equals(raw);
        }
        if (encodedPassword.startsWith(BCRYPT_PREFIX)) {
            return bcryptEncoder.matches(raw, encodedPassword.substring(BCRYPT_PREFIX.length()));
        }
        if (encodedPassword.startsWith("$2a$") || encodedPassword.startsWith("$2b$") || encodedPassword.startsWith("$2y$")) {
            return bcryptEncoder.matches(raw, encodedPassword);
        }
        return false;
    }
}
