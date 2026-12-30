package com.cudx.cloud.common.security;

import com.cudx.cloud.common.constant.TenantConstants;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 轻量级零外部依赖 HS256 JWT 工具（RFC 7519）。
 * <p>
 * 供 {@code cudx-system-service} 签发访问令牌，以及 {@code cudx-gateway} 校验并提取用户身份、角色与功能权限声明。
 */
public final class JwtTokenUtil {

    private static final String HEADER_JSON = "{\"alg\":\"HS256\",\"typ\":\"JWT\"}";
    private static final String HEADER_B64 = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(HEADER_JSON.getBytes(StandardCharsets.UTF_8));
    private static final String HMAC_ALG = "HmacSHA256";

    /** 私有构造器，禁止外部实例化 */
    private JwtTokenUtil() {}

    /**
     * 解析后的 JWT 身份、激活组织与权限声明对象。
     */
    public record JwtClaims(
            String userId,
            String username,
            String nickname,
            String tenantId,
            List<String> roles,
            List<String> permissions,
            boolean isAdmin,
            long issuedAtEpochSec,
            long expiresAtEpochSec,
            String activeOrgId,
            String activeOrgCode,
            String dataScope,
            List<String> allowedOrgIds,
            String allowedOrgRef
    ) {
        /**
         * 向后兼容 13 参构造器（未包含大组织外置引用 ID）。
         */
        public JwtClaims(
                String userId,
                String username,
                String nickname,
                String tenantId,
                List<String> roles,
                List<String> permissions,
                boolean isAdmin,
                long issuedAtEpochSec,
                long expiresAtEpochSec,
                String activeOrgId,
                String activeOrgCode,
                String dataScope,
                List<String> allowedOrgIds
        ) {
            this(userId, username, nickname, tenantId, roles, permissions, isAdmin,
                    issuedAtEpochSec, expiresAtEpochSec, activeOrgId, activeOrgCode,
                    dataScope, allowedOrgIds, "");
        }

        /**
         * 向后兼容 9 参构造器（未包含组织上下文声明）。
         */
        public JwtClaims(
                String userId,
                String username,
                String nickname,
                String tenantId,
                List<String> roles,
                List<String> permissions,
                boolean isAdmin,
                long issuedAtEpochSec,
                long expiresAtEpochSec
        ) {
            this(userId, username, nickname, tenantId, roles, permissions, isAdmin,
                    issuedAtEpochSec, expiresAtEpochSec, "", "",
                    isAdmin ? DataScopeType.ALL.name() : DataScopeType.SELF.name(), List.of(), "");
        }

        /**
         * 将角色列表拼接为逗号分隔的请求头字符串。
         *
         * @return 逗号分隔的角色字符串
         */
        public String rolesHeaderValue() {
            return roles == null || roles.isEmpty() ? "" : String.join(",", roles);
        }

        /**
         * 将权限码列表拼接为逗号分隔的请求头字符串。
         *
         * @return 逗号分隔的权限码字符串
         */
        public String permissionsHeaderValue() {
            return permissions == null || permissions.isEmpty() ? "" : String.join(",", permissions);
        }

        /**
         * 将允许访问的组织 ID 列表拼接为逗号分隔的请求头字符串。
         *
         * @return 逗号分隔的组织 ID 字符串
         */
        public String allowedOrgIdsHeaderValue() {
            return allowedOrgIds == null || allowedOrgIds.isEmpty() ? "" : String.join(",", allowedOrgIds);
        }
    }

    /**
     * JWT 签发参数对象（含激活组织与数据权限声明）。
     */
    public record JwtIssueRequest(
            String secret,
            String userId,
            String username,
            String nickname,
            String tenantId,
            List<String> roles,
            List<String> permissions,
            boolean admin,
            long ttlSeconds,
            String activeOrgId,
            String activeOrgCode,
            String dataScope,
            List<String> allowedOrgIds
    ) {
        /**
         * 向后兼容 9 参构造器（未携带组织与数据权限信息时默认最小权限）。
         */
        public JwtIssueRequest(
                String secret,
                String userId,
                String username,
                String nickname,
                String tenantId,
                List<String> roles,
                List<String> permissions,
                boolean admin,
                long ttlSeconds
        ) {
            this(secret, userId, username, nickname, tenantId, roles, permissions, admin, ttlSeconds,
                    "", "", admin ? DataScopeType.ALL.name() : DataScopeType.SELF.name(), List.of());
        }
    }

    /**
     * 签发 HS256 JWT（含角色、权限码、激活组织与数据权限声明）。
     */
    public static String generateToken(JwtIssueRequest req) {
        long now = Instant.now().getEpochSecond();
        long exp = now + Math.max(60, req.ttlSeconds());
        String rolesCsv = req.roles() == null ? "" : String.join(",", req.roles());
        String permsCsv = req.permissions() == null ? "" : String.join(",", req.permissions());
        List<String> rawAllowedOrgs = req.allowedOrgIds() == null ? List.of() : req.allowedOrgIds();
        boolean exceedsInline = rawAllowedOrgs.size() > AuthHeaderConstants.MAX_INLINE_ALLOWED_ORG_IDS;
        String allowedOrgsCsv = exceedsInline ? "" : String.join(",", rawAllowedOrgs);
        String allowedOrgRef = exceedsInline ? AuthScopeCacheConstants.computeOrgSetRef(rawAllowedOrgs) : "";
        String orgId = req.activeOrgId() != null ? req.activeOrgId() : "";
        String orgCode = req.activeOrgCode() != null ? req.activeOrgCode() : "";
        String dataScope = (req.dataScope() != null && !req.dataScope().isBlank())
                ? req.dataScope()
                : (req.admin() ? DataScopeType.ALL.name() : DataScopeType.SELF.name());

        String payloadJson = "{"
                + "\"sub\":\"" + escapeJson(req.userId()) + "\","
                + "\"username\":\"" + escapeJson(req.username()) + "\","
                + "\"nickname\":\"" + escapeJson(req.nickname()) + "\","
                + "\"tenantId\":\"" + escapeJson(req.tenantId()) + "\","
                + "\"orgId\":\"" + escapeJson(orgId) + "\","
                + "\"orgCode\":\"" + escapeJson(orgCode) + "\","
                + "\"dataScope\":\"" + escapeJson(dataScope) + "\","
                + "\"allowedOrgIds\":\"" + escapeJson(allowedOrgsCsv) + "\","
                + "\"allowedOrgRef\":\"" + escapeJson(allowedOrgRef) + "\","
                + "\"roles\":\"" + escapeJson(rolesCsv) + "\","
                + "\"perms\":\"" + escapeJson(permsCsv) + "\","
                + "\"admin\":" + req.admin() + ","
                + "\"iat\":" + now + ","
                + "\"exp\":" + exp
                + "}";

        String payloadB64 = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payloadJson.getBytes(StandardCharsets.UTF_8));
        String signingInput = HEADER_B64 + "." + payloadB64;
        String sigB64 = sign(signingInput, req.secret());
        return signingInput + "." + sigB64;
    }

    /**
     * 校验签名与过期时间并解析声明；非法或已过期返回 {@link Optional#empty()}。
     */
    public static Optional<JwtClaims> parseAndVerify(String token, String secret) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        String[] parts = token.trim().split("\\.");
        if (parts.length != 3) {
            return Optional.empty();
        }
        String signingInput = parts[0] + "." + parts[1];
        String expectedSig = sign(signingInput, secret);
        if (!MessageDigest.isEqual(
                expectedSig.getBytes(StandardCharsets.UTF_8),
                parts[2].getBytes(StandardCharsets.UTF_8))) {
            return Optional.empty();
        }

        try {
            String payloadJson = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
            Map<String, String> fields = parseFlatJson(payloadJson);
            long exp = Long.parseLong(fields.getOrDefault("exp", "0"));
            long iat = Long.parseLong(fields.getOrDefault("iat", "0"));
            if (exp <= Instant.now().getEpochSecond()) {
                return Optional.empty();
            }
            String sub = fields.get("sub");
            if (sub == null || sub.isBlank()) {
                return Optional.empty();
            }
            List<String> roles = splitCsv(fields.getOrDefault("roles", ""), true);
            List<String> perms = splitCsv(fields.getOrDefault("perms", ""), false);
            boolean isAdmin = "true".equalsIgnoreCase(fields.getOrDefault("admin", "false"));
            String orgId = fields.getOrDefault("orgId", "");
            String orgCode = fields.getOrDefault("orgCode", "");
            String dataScope = fields.getOrDefault("dataScope", "");
            if (dataScope.isBlank()) {
                dataScope = isAdmin ? DataScopeType.ALL.name() : DataScopeType.SELF.name();
            }
            List<String> allowedOrgIds = splitCsv(fields.getOrDefault("allowedOrgIds", ""), false);
            String allowedOrgRef = fields.getOrDefault("allowedOrgRef", "");
            return Optional.of(new JwtClaims(
                    sub,
                    fields.getOrDefault("username", ""),
                    fields.getOrDefault("nickname", ""),
                    fields.getOrDefault("tenantId", TenantConstants.DEFAULT_TENANT),
                    List.copyOf(roles),
                    List.copyOf(perms),
                    isAdmin,
                    iat,
                    exp,
                    orgId,
                    orgCode,
                    dataScope,
                    List.copyOf(allowedOrgIds),
                    allowedOrgRef
            ));
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

    /**
     * 将逗号分隔的字符串拆分为列表，并按需转换为大写。
     *
     * @param csv       逗号分隔字符串
     * @param uppercase 是否转为全大写
     * @return 拆分后的非空元素列表
     */
    private static List<String> splitCsv(String csv, boolean uppercase) {
        List<String> list = new ArrayList<>();
        if (csv != null && !csv.isBlank()) {
            for (String item : csv.split(",")) {
                if (!item.isBlank()) {
                    String trimmed = item.trim();
                    list.add(uppercase ? trimmed.toUpperCase(Locale.ROOT) : trimmed);
                }
            }
        }
        return list;
    }

    /**
     * 使用 HmacSHA256 算法对签发内容进行签名并返回 Base64URL 编码结果。
     *
     * @param data   待签名字符串（header.payload）
     * @param secret 签名密钥，为空时回退默认密钥
     * @return Base64URL 编码的签名字符串
     */
    private static String sign(String data, String secret) {
        try {
            String effectiveSecret = (secret == null || secret.isBlank())
                    ? AuthHeaderConstants.DEFAULT_JWT_SECRET
                    : secret;
            Mac mac = Mac.getInstance(HMAC_ALG);
            mac.init(new SecretKeySpec(effectiveSecret.getBytes(StandardCharsets.UTF_8), HMAC_ALG));
            byte[] sig = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(sig);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to sign JWT", ex);
        }
    }

    /**
     * 对 JSON 字符串值中的特殊字符进行转义。
     *
     * @param s 原始字符串
     * @return 转义后的 JSON 安全字符串
     */
    private static String escapeJson(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    /**
     * 轻量解析单层扁平 JSON 对象为键值对 Map。
     *
     * @param json 扁平 JSON 文本
     * @return 解析后的键值映射
     */
    private static Map<String, String> parseFlatJson(String json) {
        Map<String, String> map = new LinkedHashMap<>();
        int i = 0;
        int n = json.length();
        while (i < n && json.charAt(i) != '{') i++;
        if (i >= n) return map;
        i++;
        while (i < n) {
            while (i < n && (Character.isWhitespace(json.charAt(i)) || json.charAt(i) == ',')) i++;
            if (i >= n || json.charAt(i) == '}') break;
            if (json.charAt(i) != '"') break;
            StringBuilder key = new StringBuilder();
            i = readJsonString(json, i + 1, key);
            while (i < n && (Character.isWhitespace(json.charAt(i)) || json.charAt(i) == ':')) i++;
            if (i >= n) break;
            if (json.charAt(i) == '"') {
                StringBuilder val = new StringBuilder();
                i = readJsonString(json, i + 1, val);
                map.put(key.toString(), val.toString());
            } else {
                int start = i;
                while (i < n && json.charAt(i) != ',' && json.charAt(i) != '}' && !Character.isWhitespace(json.charAt(i))) {
                    i++;
                }
                map.put(key.toString(), json.substring(start, i));
            }
        }
        return map;
    }

    /**
     * 从指定起始位置读取 JSON 字符串字面量并还原转义字符。
     *
     * @param json  完整 JSON 文本
     * @param start 起始引号之后的索引位置
     * @param out   用于写入解析结果的字符串缓冲
     * @return 结束引号之后的下一个字符索引
     */
    private static int readJsonString(String json, int start, StringBuilder out) {
        int i = start;
        int n = json.length();
        while (i < n) {
            char c = json.charAt(i++);
            if (c == '"') {
                return i;
            }
            if (c == '\\' && i < n) {
                char esc = json.charAt(i++);
                switch (esc) {
                    case '"' -> out.append('"');
                    case '\\' -> out.append('\\');
                    case '/' -> out.append('/');
                    case 'b' -> out.append('\b');
                    case 'f' -> out.append('\f');
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case 'u' -> {
                        if (i + 4 <= n) {
                            out.append((char) Integer.parseInt(json.substring(i, i + 4), 16));
                            i += 4;
                        }
                    }
                    default -> out.append(esc);
                }
            } else {
                out.append(c);
            }
        }
        return i;
    }
}
