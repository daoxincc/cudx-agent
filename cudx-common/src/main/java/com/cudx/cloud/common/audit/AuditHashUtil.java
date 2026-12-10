package com.cudx.cloud.common.audit;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 审计记录 SHA-256 哈希链工具：
 * 通过将前一条记录的 {@code prevHash} 与当前记录核心字段串联求哈希，实现 Append-Only 防篡改校验。
 */
public final class AuditHashUtil {

    public static final String GENESIS_HASH = "0000000000000000000000000000000000000000000000000000000000000000";

    private AuditHashUtil() {}

    public static String computeChainHash(String prevHash, String... parts) {
        StringBuilder sb = new StringBuilder();
        sb.append(prevHash == null || prevHash.isBlank() ? GENESIS_HASH : prevHash);
        if (parts != null) {
            for (String part : parts) {
                sb.append('|').append(part == null ? "" : part);
            }
        }
        return sha256Hex(sb.toString());
    }

    public static String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", e);
        }
    }
}
