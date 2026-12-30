package com.cudx.cloud.common.security;

import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.exception.CommonErrorCode;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * 统一 URL 安全与 SSRF 防护校验器。
 * <p>
 * 提供两种校验模式，并支持将一次性 DNS 解析且校验通过的 {@link InetAddress} 列表通过 {@link ValidatedTarget}
 * 返回给底层 HTTP 连接层绑定（IP Pinning），彻底消除“先校验、后建连再次解析”导致的 DNS Rebinding（TOCTOU）漏洞：
 * <ul>
 *     <li><b>严格公网模式（{@link #resolveExternalUrl(String)} / {@link #validateExternalUrl(String)}）</b>：
 *         用于网页抓取、用户自定义外部地址等非受控目标，强制限制 {@code http/https} 协议，拦截本地/元数据保留域名，
 *         解析 DNS 并拦截所有回环、私有内网、CGNAT、链路本地（云元数据）、未指定、多播、保留测试段与 IPv6 特殊网段；</li>
 *     <li><b>受控服务端点模式（{@link #resolveControlledEndpointUrl(String)} / {@link #validateControlledEndpointUrl(String)}）</b>：
 *         用于管理员配置的模型推理服务、受控内网 Webhook 等可信端点，强制限制 {@code http/https} 协议，
 *         严格拦截云元数据域名/IP（如 {@code 169.254.0.0/16}、{@code 100.100.100.200}、{@code fd00:ec2::254}）、
 *         未指定地址（{@code 0.0.0.0/8}、{@code ::}）、广播与多播地址。</li>
 * </ul>
 */
public final class UrlSafetyValidator {

    private static final String HTTP = "http";
    private static final String HTTPS = "https";
    private static final int MAX_PORT = 65535;
    private static final HostResolver DEFAULT_HOST_RESOLVER = InetAddress::getAllByName;

    /** AWS IMDSv2 IPv6 元数据地址 {@code fd00:ec2::254} 原始 16 字节。 */
    private static final byte[] AWS_IPV6_METADATA_BYTES = new byte[]{
            (byte) 0xfd, 0x00, 0x0e, (byte) 0xc2,
            0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x02, 0x54
    };

    /** 私有构造器，禁止外部实例化 */
    private UrlSafetyValidator() {
    }

    /**
     * 主机名 DNS 解析器抽象（默认委托 {@link InetAddress#getAllByName(String)}，便于安全单测模拟 DNS Rebinding）。
     */
    @FunctionalInterface
    public interface HostResolver {
        /**
         * 将主机名解析为全部 IP 地址。
         *
         * @param host 主机名或 IP 字面量
         * @return 解析得到的 IP 地址数组
         * @throws UnknownHostException 无法解析主机名时抛出
         */
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    /**
     * 经过 SSRF 校验并绑定 DNS 解析结果的出站目标对象。
     *
     * @param uri       规范化后的目标 URI
     * @param host      归一化后的主机名（小写、去除尾部点号与 IPv6 方括号）
     * @param addresses 本次校验通过的全部解析 IP 地址（不可变列表）
     */
    public record ValidatedTarget(URI uri, String host, List<InetAddress> addresses) {
        public ValidatedTarget {
            addresses = addresses == null ? List.of() : List.copyOf(addresses);
        }
    }

    /**
     * 校验非受控外部 URL（严格禁止访问内网、回环与云元数据地址）。
     *
     * @param rawUrl 待校验的原始 URL
     * @return 校验通过后的规范化 {@link URI}
     */
    public static URI validateExternalUrl(String rawUrl) {
        return resolveExternalUrl(rawUrl).uri();
    }

    /**
     * 校验非受控外部 URL 并返回已校验的 DNS 解析结果，供出站连接层直接绑定 IP。
     *
     * @param rawUrl 待校验的原始 URL
     * @return 包含 URI 与已校验 IP 列表的 {@link ValidatedTarget}
     */
    public static ValidatedTarget resolveExternalUrl(String rawUrl) {
        return resolveExternalUrl(rawUrl, DEFAULT_HOST_RESOLVER);
    }

    /**
     * 使用指定 DNS 解析器校验非受控外部 URL 并返回已校验的解析结果。
     *
     * @param rawUrl   待校验的原始 URL
     * @param resolver 自定义 DNS 解析器（传 {@code null} 时使用系统默认解析器）
     * @return 包含 URI 与已校验 IP 列表的 {@link ValidatedTarget}
     */
    public static ValidatedTarget resolveExternalUrl(String rawUrl, HostResolver resolver) {
        URI uri = parseAndCheckScheme(rawUrl);
        String normalizedHost = normalizeHost(uri.getHost());
        InetAddress[] addresses = resolveAndValidateHost(normalizedHost, true, resolver);
        return new ValidatedTarget(uri, normalizedHost, List.of(addresses));
    }

    /**
     * 校验受控服务端点 URL（允许管理员配置本地/内网服务，但强制禁止非 HTTP 协议与云元数据地址）。
     *
     * @param rawUrl 待校验的原始 URL
     * @return 校验通过后的规范化 {@link URI}
     */
    public static URI validateControlledEndpointUrl(String rawUrl) {
        return resolveControlledEndpointUrl(rawUrl).uri();
    }

    /**
     * 校验受控服务端点 URL 并返回已校验的 DNS 解析结果，供出站连接层直接绑定 IP。
     *
     * @param rawUrl 待校验的原始 URL
     * @return 包含 URI 与已校验 IP 列表的 {@link ValidatedTarget}
     */
    public static ValidatedTarget resolveControlledEndpointUrl(String rawUrl) {
        return resolveControlledEndpointUrl(rawUrl, DEFAULT_HOST_RESOLVER);
    }

    /**
     * 使用指定 DNS 解析器校验受控服务端点 URL 并返回已校验的解析结果。
     *
     * @param rawUrl   待校验的原始 URL
     * @param resolver 自定义 DNS 解析器（传 {@code null} 时使用系统默认解析器）
     * @return 包含 URI 与已校验 IP 列表的 {@link ValidatedTarget}
     */
    public static ValidatedTarget resolveControlledEndpointUrl(String rawUrl, HostResolver resolver) {
        URI uri = parseAndCheckScheme(rawUrl);
        String normalizedHost = normalizeHost(uri.getHost());
        InetAddress[] addresses = resolveAndValidateHost(normalizedHost, false, resolver);
        return new ValidatedTarget(uri, normalizedHost, List.of(addresses));
    }

    /**
     * 解析主机名并对全部返回 IP 执行 SSRF 安全校验（供底层 HTTP {@code DnsResolver} 在建连期直接调用）。
     *
     * @param host           待解析主机名
     * @param strictExternal {@code true} 启用严格公网模式，{@code false} 启用受控端点模式
     * @param resolver       DNS 解析器（传 {@code null} 时使用系统默认解析器）
     * @return 全部校验通过的 IP 地址数组
     */
    public static InetAddress[] resolveAndValidateHost(String host, boolean strictExternal, HostResolver resolver) {
        String normalizedHost = normalizeHost(host);
        if (normalizedHost.isEmpty()) {
            // 目标 URL 缺少有效主机名
            throw BusinessException.of(CommonErrorCode.URL_HOST_MISSING);
        }
        if (strictExternal && isBlockedHostname(normalizedHost)) {
            // 禁止访问受限的内网或本地地址
            throw BusinessException.of(CommonErrorCode.URL_LOCAL_OR_PRIVATE_FORBIDDEN);
        }
        if (!strictExternal && isMetadataHostname(normalizedHost)) {
            // 目标地址属于受禁用的云元数据域名
            throw BusinessException.of(CommonErrorCode.URL_METADATA_HOST_FORBIDDEN);
        }
        InetAddress[] addresses = resolveHost(normalizedHost, resolver);
        for (InetAddress addr : addresses) {
            if (strictExternal) {
                if (isDisallowedExternalAddress(addr)) {
                    // 禁止访问内网、回环或元数据地址
                    throw BusinessException.of(CommonErrorCode.URL_PRIVATE_OR_METADATA_FORBIDDEN);
                }
            } else {
                if (isMetadataOrInvalidAddress(addr)) {
                    // 目标地址属于受禁用的元数据或非法网段
                    throw BusinessException.of(CommonErrorCode.URL_METADATA_OR_INVALID_SEGMENT);
                }
            }
        }
        return addresses;
    }

    /**
     * 归一化主机名：去除空白、IPv6 方括号及 FQDN 末尾多余点号，并统一转小写。
     *
     * @param host 原始主机名
     * @return 归一化后的主机名
     */
    static String normalizeHost(String host) {
        if (host == null) {
            return "";
        }
        String trimmed = host.trim();
        if (trimmed.startsWith("[") && trimmed.endsWith("]") && trimmed.length() > 2) {
            trimmed = trimmed.substring(1, trimmed.length() - 1);
        }
        while (trimmed.endsWith(".")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed.toLowerCase(Locale.ROOT);
    }

    /**
     * 解析 URL 并校验协议、认证凭据、主机名与端口合法性。
     *
     * @param rawUrl 原始 URL 字符串
     * @return 解析后的 URI
     */
    private static URI parseAndCheckScheme(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            // 目标 URL 不能为空
            throw BusinessException.of(CommonErrorCode.URL_REQUIRED);
        }
        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (IllegalArgumentException ex) {
            // 目标 URL 格式非法
            throw BusinessException.of(CommonErrorCode.URL_INVALID_FORMAT);
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!HTTP.equalsIgnoreCase(scheme) && !HTTPS.equalsIgnoreCase(scheme))) {
            // 仅允许使用 http 或 https 协议
            throw BusinessException.of(CommonErrorCode.URL_SCHEME_NOT_ALLOWED);
        }
        if (uri.getUserInfo() != null && !uri.getUserInfo().isBlank()) {
            // 目标 URL 不允许携带内嵌认证凭据
            throw BusinessException.of(CommonErrorCode.URL_USERINFO_FORBIDDEN);
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            // 目标 URL 缺少有效主机名
            throw BusinessException.of(CommonErrorCode.URL_HOST_MISSING);
        }
        int port = uri.getPort();
        if (port == 0 || port > MAX_PORT) {
            // 目标 URL 端口非法
            throw BusinessException.of(CommonErrorCode.URL_PORT_INVALID);
        }
        return uri;
    }

    /**
     * 判断主机名是否命中本地、内网或云元数据保留域名。
     *
     * @param normalizedHost 归一化后的小写主机名
     * @return 命中禁止域名返回 {@code true}
     */
    private static boolean isBlockedHostname(String normalizedHost) {
        return "localhost".equals(normalizedHost)
                || normalizedHost.endsWith(".localhost")
                || normalizedHost.endsWith(".local")
                || normalizedHost.endsWith(".localdomain")
                || normalizedHost.endsWith(".internal")
                || isMetadataHostname(normalizedHost);
    }

    /**
     * 判断主机名是否命中云厂商元数据保留域名（严格模式与受控模式均拦截）。
     *
     * @param normalizedHost 归一化后的小写主机名
     * @return 命中云元数据域名返回 {@code true}
     */
    private static boolean isMetadataHostname(String normalizedHost) {
        return "metadata.google.internal".equals(normalizedHost)
                || "metadata.goog".equals(normalizedHost)
                || "metadata".equals(normalizedHost)
                || "instance-data".equals(normalizedHost);
    }

    /**
     * 通过指定或默认解析器解析主机名对应的全部 IP 地址。
     *
     * @param host     归一化后的主机名
     * @param resolver DNS 解析器
     * @return 解析结果数组
     */
    private static InetAddress[] resolveHost(String host, HostResolver resolver) {
        HostResolver effective = Objects.requireNonNullElse(resolver, DEFAULT_HOST_RESOLVER);
        try {
            InetAddress[] addresses = effective.resolve(host);
            if (addresses == null || addresses.length == 0) {
                // 无法解析目标主机地址
                throw BusinessException.of(CommonErrorCode.URL_HOST_UNRESOLVABLE);
            }
            return addresses;
        } catch (UnknownHostException ex) {
            // 无法解析目标主机地址: {0}
            throw BusinessException.of(CommonErrorCode.URL_HOST_UNRESOLVABLE_DETAIL, host);
        }
    }

    /**
     * 检查 IP 是否属于禁止外部请求访问的地址段（回环、私有、链路本地、CGNAT、未指定、多播、保留测试段与 IPv6 特殊段）。
     *
     * @param addr 待检查 IP 地址
     * @return 禁止访问返回 {@code true}
     */
    static boolean isDisallowedExternalAddress(InetAddress addr) {
        if (isMetadataOrInvalidAddress(addr) || addr.isLoopbackAddress() || addr.isSiteLocalAddress()) {
            return true;
        }
        byte[] bytes = addr.getAddress();
        if (bytes.length == 4) {
            return isDisallowedExternalIpv4(bytes);
        }
        if (addr instanceof Inet6Address) {
            return isDisallowedExternalIpv6(bytes);
        }
        return false;
    }

    /**
     * 检查 IPv4 地址是否属于非公网或保留地址段。
     *
     * @param bytes 4 字节 IPv4 地址
     * @return 禁止外部访问返回 {@code true}
     */
    private static boolean isDisallowedExternalIpv4(byte[] bytes) {
        int b0 = bytes[0] & 0xFF;
        int b1 = bytes[1] & 0xFF;
        int b2 = bytes[2] & 0xFF;
        // 0.0.0.0/8 ("This" network)
        if (b0 == 0) {
            return true;
        }
        // 100.64.0.0/10 (Carrier-Grade NAT / 容器与云内网常用段)
        if (b0 == 100 && b1 >= 64 && b1 <= 127) {
            return true;
        }
        // 192.0.0.0/24 (IETF Protocol Assignments) & 192.0.2.0/24 (TEST-NET-1)
        if (b0 == 192 && b1 == 0 && (b2 == 0 || b2 == 2)) {
            return true;
        }
        // 198.18.0.0/15 (Benchmarking)
        if (b0 == 198 && (b1 == 18 || b1 == 19)) {
            return true;
        }
        // 198.51.100.0/24 (TEST-NET-2)
        if (b0 == 198 && b1 == 51 && b2 == 100) {
            return true;
        }
        // 203.0.113.0/24 (TEST-NET-3)
        if (b0 == 203 && b1 == 0 && b2 == 113) {
            return true;
        }
        // 240.0.0.0/4 (Reserved for Future Use, 含 255.255.255.255 广播地址)
        return b0 >= 240;
    }

    /**
     * 检查 IPv6 地址是否属于 ULA、文档段、隧道过渡段（NAT64 / 6to4 / Teredo）或嵌入非法 IPv4。
     *
     * @param bytes 16 字节 IPv6 地址
     * @return 禁止外部访问返回 {@code true}
     */
    private static boolean isDisallowedExternalIpv6(byte[] bytes) {
        int b0 = bytes[0] & 0xFF;
        int b1 = bytes[1] & 0xFF;
        int b2 = bytes[2] & 0xFF;
        int b3 = bytes[3] & 0xFF;
        // fc00::/7 (IPv6 Unique Local Address)
        if ((b0 & 0xFE) == 0xFC) {
            return true;
        }
        // 2001:db8::/32 (Documentation)
        if (b0 == 0x20 && b1 == 0x01 && b2 == 0x0D && b3 == 0xB8) {
            return true;
        }
        // 2001:0000::/32 (Teredo)
        if (b0 == 0x20 && b1 == 0x01 && b2 == 0x00 && b3 == 0x00) {
            return true;
        }
        // 2002::/16 (6to4)
        if (b0 == 0x20 && b1 == 0x02) {
            return true;
        }
        // 64:ff9b::/96 & 64:ff9b:1::/48 (NAT64)
        if (b0 == 0x00 && b1 == 0x64 && b2 == 0xFF && b3 == 0x9B) {
            return true;
        }
        // 100::/64 (Discard-Only Address Block)
        if (b0 == 0x01 && b1 == 0x00 && isZeroRange(bytes, 2, 8)) {
            return true;
        }
        // 兜底检查 IPv4-mapped (::ffff:x.x.x.x) 与 IPv4-compatible (::x.x.x.x)
        InetAddress embeddedV4 = extractEmbeddedIpv4(bytes);
        return embeddedV4 != null && isDisallowedExternalAddress(embeddedV4);
    }

    /**
     * 检查 IP 是否属于云元数据（169.254.0.0/16、100.100.100.200、fe80::/10、fd00:ec2::254）、
     * 未指定地址（0.0.0.0/8、::）、广播地址或多播地址。
     *
     * @param addr 待检查 IP 地址
     * @return 禁止访问返回 {@code true}
     */
    static boolean isMetadataOrInvalidAddress(InetAddress addr) {
        if (addr.isLinkLocalAddress() || addr.isAnyLocalAddress() || addr.isMulticastAddress()) {
            return true;
        }
        byte[] bytes = addr.getAddress();
        if (bytes.length == 4) {
            int b0 = bytes[0] & 0xFF;
            int b1 = bytes[1] & 0xFF;
            int b2 = bytes[2] & 0xFF;
            int b3 = bytes[3] & 0xFF;
            // 0.0.0.0/8 ("This" network)
            if (b0 == 0) {
                return true;
            }
            // 阿里云元数据地址 100.100.100.200
            if (b0 == 100 && b1 == 100 && b2 == 100 && b3 == 200) {
                return true;
            }
            // 255.255.255.255 有限广播地址
            if (b0 == 255 && b1 == 255 && b2 == 255 && b3 == 255) {
                return true;
            }
        } else if (bytes.length == 16) {
            // AWS IMDSv2 IPv6 元数据地址 fd00:ec2::254
            if (Arrays.equals(bytes, AWS_IPV6_METADATA_BYTES)) {
                return true;
            }
            InetAddress embeddedV4 = extractEmbeddedIpv4(bytes);
            if (embeddedV4 != null && isMetadataOrInvalidAddress(embeddedV4)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 从 IPv4-mapped / IPv4-compatible / NAT64 IPv6 地址中提取末 4 字节 IPv4 地址。
     *
     * @param ipv6Bytes 16 字节 IPv6 地址
     * @return 提取出的 IPv4 地址，非嵌入形态返回 {@code null}
     */
    private static InetAddress extractEmbeddedIpv4(byte[] ipv6Bytes) {
        boolean isMapped = isZeroRange(ipv6Bytes, 0, 10)
                && (ipv6Bytes[10] & 0xFF) == 0xFF
                && (ipv6Bytes[11] & 0xFF) == 0xFF;
        boolean isCompatible = isZeroRange(ipv6Bytes, 0, 12)
                && !(ipv6Bytes[12] == 0 && ipv6Bytes[13] == 0 && ipv6Bytes[14] == 0
                && (ipv6Bytes[15] == 0 || ipv6Bytes[15] == 1));
        boolean isNat64 = (ipv6Bytes[0] & 0xFF) == 0x00
                && (ipv6Bytes[1] & 0xFF) == 0x64
                && (ipv6Bytes[2] & 0xFF) == 0xFF
                && (ipv6Bytes[3] & 0xFF) == 0x9B
                && isZeroRange(ipv6Bytes, 4, 12);
        if (!isMapped && !isCompatible && !isNat64) {
            return null;
        }
        try {
            return InetAddress.getByAddress(Arrays.copyOfRange(ipv6Bytes, 12, 16));
        } catch (UnknownHostException ex) {
            return null;
        }
    }

    /**
     * 检查字节数组 {@code [from, to)} 区间是否全为 0。
     *
     * @param bytes 待检查字节数组
     * @param from  起始下标（包含）
     * @param to    结束下标（不包含）
     * @return 区间内全部字节均为 0 返回 {@code true}
     */
    private static boolean isZeroRange(byte[] bytes, int from, int to) {
        for (int i = from; i < to; i++) {
            if (bytes[i] != 0) {
                return false;
            }
        }
        return true;
    }
}
