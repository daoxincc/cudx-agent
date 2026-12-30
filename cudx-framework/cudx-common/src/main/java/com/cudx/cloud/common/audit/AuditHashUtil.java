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

    /** 私有构造器，禁止外部实例化 */
    private AuditHashUtil() {}

    /**
     * 计算链式审计哈希值（将前驱哈希与当前记录核心字段串联后求 SHA-256）。
     *
     * @param prevHash 前一条审计记录哈希，为空时使用创世哈希 {@link #GENESIS_HASH}
     * @param parts    当前记录参与哈希计算的核心字段列表
     * @return 64 位小写十六进制 SHA-256 哈希串
     */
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

    /**
     * 对输入文本执行 SHA-256 摘要并返回小写十六进制字符串。
     *
     * @param input 待计算哈希的文本
     * @return 64 位小写十六进制 SHA-256 哈希串
     */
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
