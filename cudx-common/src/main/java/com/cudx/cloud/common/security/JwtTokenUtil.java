package com.cudx.cloud.common.security;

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

    private JwtTokenUtil() {}

    public record JwtClaims(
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
        public String rolesHeaderValue() {
            return roles == null || roles.isEmpty() ? "" : String.join(",", roles);
        }

        public String permissionsHeaderValue() {
            return permissions == null || permissions.isEmpty() ? "" : String.join(",", permissions);
        }
    }

    /**
     * 签发 HS256 JWT（不含权限列表的重载，保留兼容）。
     */
    public static String generateToken(
            String secret,
            String userId,
            String username,
            String nickname,
            String tenantId,
            List<String> roles,
            boolean isAdmin,
            long ttlSeconds
    ) {
        return generateToken(secret, userId, username, nickname, tenantId, roles, List.of(), isAdmin, ttlSeconds);
    }

    /**
     * 签发 HS256 JWT（含角色与权限码声明）。
     */
    public static String generateToken(
            String secret,
            String userId,
            String username,
            String nickname,
            String tenantId,
            List<String> roles,
            List<String> permissions,
            boolean isAdmin,
            long ttlSeconds
    ) {
        long now = Instant.now().getEpochSecond();
        long exp = now + Math.max(60, ttlSeconds);
        String rolesCsv = roles == null ? "" : String.join(",", roles);
        String permsCsv = permissions == null ? "" : String.join(",", permissions);

        String payloadJson = "{"
                + "\"sub\":\"" + escapeJson(userId) + "\","
                + "\"username\":\"" + escapeJson(username) + "\","
                + "\"nickname\":\"" + escapeJson(nickname) + "\","
                + "\"tenantId\":\"" + escapeJson(tenantId) + "\","
                + "\"roles\":\"" + escapeJson(rolesCsv) + "\","
                + "\"perms\":\"" + escapeJson(permsCsv) + "\","
                + "\"admin\":" + isAdmin + ","
                + "\"iat\":" + now + ","
                + "\"exp\":" + exp
                + "}";

        String payloadB64 = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payloadJson.getBytes(StandardCharsets.UTF_8));
        String signingInput = HEADER_B64 + "." + payloadB64;
        String sigB64 = sign(signingInput, secret);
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
            return Optional.of(new JwtClaims(
                    sub,
                    fields.getOrDefault("username", ""),
                    fields.getOrDefault("nickname", ""),
                    fields.getOrDefault("tenantId", "default"),
                    List.copyOf(roles),
                    List.copyOf(perms),
                    isAdmin,
                    iat,
                    exp
            ));
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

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
