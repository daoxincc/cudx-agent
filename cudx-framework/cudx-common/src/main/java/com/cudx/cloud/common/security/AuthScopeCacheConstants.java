package com.cudx.cloud.common.security;

import com.cudx.cloud.common.constant.TenantConstants;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;

/**
 * 动态数据权限快照、租户/用户版本号与大组织集合内容寻址缓存键常量与工具。
 * <p>
 * 键格式统一遵循 {@code cudx:<module>:<domain>:<tenantId>:<id>}，并统一配备 TTL：
 * <ul>
 *   <li>租户权限结构版本号：{@code cudx:system:authver:<tenantId>:tenant}（角色/权限/数据范围/组织树变更递增）</li>
 *   <li>单用户权限版本号：{@code cudx:system:authver:<tenantId>:<userId>}（用户状态/删除/任职变更递增）</li>
 *   <li>用户激活组织权限快照：{@code cudx:system:authctx:<tenantId>:<userId>:<orgKey>}（TTL 15 分钟）</li>
 *   <li>大组织集合内容寻址键：{@code cudx:system:orgset:<tenantId>:<refId>}（TTL 20 分钟，按内容哈希不可变复用）</li>
 * </ul>
 */
public final class AuthScopeCacheConstants {

    /** 权限版本号键前缀。 */
    private static final String VERSION_KEY_PREFIX = "cudx:system:authver:";

    /** 用户激活组织动态权限快照键前缀。 */
    private static final String SNAPSHOT_KEY_PREFIX = "cudx:system:authctx:";

    /** 大组织集合内容寻址键前缀。 */
    private static final String ORG_SET_KEY_PREFIX = "cudx:system:orgset:";

    /** 租户结构版本号固定槽位标识。 */
    private static final String TENANT_VERSION_SLOT = "tenant";

    /** 无激活组织时的键槽位占位标识。 */
    private static final String EMPTY_ORG_SLOT = "none";

    /** 内容寻址引用摘要长度（24 位十六进制，96 bit 碰撞空间）。 */
    private static final int REF_HEX_LENGTH = 24;

    /** 版本号键 TTL（7 天）。 */
    public static final Duration VERSION_TTL = Duration.ofDays(7);

    /** 动态权限快照缓存 TTL（15 分钟）。 */
    public static final Duration SNAPSHOT_TTL = Duration.ofMinutes(15);

    /** 大组织集合外置缓存 TTL（20 分钟，略长于快照 TTL 保证下游展开窗口安全）。 */
    public static final Duration ORG_SET_TTL = Duration.ofMinutes(20);

    /** 私有构造器，禁止外部实例化 */
    private AuthScopeCacheConstants() {
    }

    /**
     * 规范化租户标识（空值自动回退默认租户）。
     *
     * @param tenantId 原始租户标识
     * @return 规范化后的租户标识
     */
    public static String normalizeTenant(String tenantId) {
        return (tenantId == null || tenantId.isBlank()) ? TenantConstants.DEFAULT_TENANT : tenantId.trim();
    }

    /**
     * 构造租户级权限结构版本号键。
     *
     * @param tenantId 租户标识
     * @return Redis 键名
     */
    public static String tenantVersionKey(String tenantId) {
        return VERSION_KEY_PREFIX + normalizeTenant(tenantId) + ":" + TENANT_VERSION_SLOT;
    }

    /**
     * 构造单用户权限版本号键。
     *
     * @param tenantId 租户标识
     * @param userId   用户主键 ID
     * @return Redis 键名
     */
    public static String userVersionKey(String tenantId, String userId) {
        String safeUser = (userId == null || userId.isBlank()) ? "anonymous" : userId.trim();
        return VERSION_KEY_PREFIX + normalizeTenant(tenantId) + ":" + safeUser;
    }

    /**
     * 将租户级版本号与单用户版本号组合为复合版本字符串。
     *
     * @param tenantVer 租户级版本号（可为空）
     * @param userVer   单用户版本号（可为空）
     * @return 复合版本号字符串，如 {@code 3:1}
     */
    public static String composeVersion(String tenantVer, String userVer) {
        String tv = (tenantVer == null || tenantVer.isBlank()) ? "0" : tenantVer.trim();
        String uv = (userVer == null || userVer.isBlank()) ? "0" : userVer.trim();
        return tv + ":" + uv;
    }

    /**
     * 构造用户激活组织动态权限快照缓存键。
     *
     * @param tenantId 租户标识
     * @param userId   用户主键 ID
     * @param orgId    激活组织 ID（可为空）
     * @return Redis 键名
     */
    public static String snapshotKey(String tenantId, String userId, String orgId) {
        String safeUser = (userId == null || userId.isBlank()) ? "anonymous" : userId.trim();
        String safeOrg = (orgId == null || orgId.isBlank()) ? EMPTY_ORG_SLOT : orgId.trim();
        return SNAPSHOT_KEY_PREFIX + normalizeTenant(tenantId) + ":" + safeUser + ":" + safeOrg;
    }

    /**
     * 构造大组织集合外置引用缓存键。
     *
     * @param tenantId 租户标识
     * @param refId    内容寻址引用 ID
     * @return Redis 键名
     */
    public static String orgSetKey(String tenantId, String refId) {
        String safeRef = (refId == null || refId.isBlank()) ? "empty" : refId.trim();
        return ORG_SET_KEY_PREFIX + normalizeTenant(tenantId) + ":" + safeRef;
    }

    /**
     * 计算组织 ID 集合的稳定内容寻址引用 ID（去重排序后取 SHA-256 前 24 位十六进制）。
     *
     * @param allowedOrgIds 允许访问的组织 ID 集合
     * @return 24 位十六进制引用 ID；集合为空时返回空串
     */
    public static String computeOrgSetRef(Collection<String> allowedOrgIds) {
        if (allowedOrgIds == null || allowedOrgIds.isEmpty()) {
            return "";
        }
        List<String> normalized = allowedOrgIds.stream()
                .filter(id -> id != null && !id.isBlank())
                .map(String::trim)
                .distinct()
                .sorted()
                .toList();
        if (normalized.isEmpty()) {
            return "";
        }
        String joined = String.join(",", normalized);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(joined.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, REF_HEX_LENGTH);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }
}
