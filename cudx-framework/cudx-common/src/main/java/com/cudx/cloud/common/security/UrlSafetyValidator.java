package com.cudx.cloud.common.security;

import com.cudx.cloud.common.exception.BusinessException;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;

/**
 * 统一 URL 安全与 SSRF 防护校验器。
 * <p>
 * 提供两种校验模式：
 * <ul>
 *     <li><b>严格公网模式（{@link #validateExternalUrl(String)}）</b>：用于网页抓取、用户自定义外部地址等非受控目标，
 *         强制限制 {@code http/https} 协议，解析 DNS 并拦截所有回环、私有内网、链路本地（云元数据）、未指定与多播地址；</li>
 *     <li><b>受控服务端点模式（{@link #validateControlledEndpointUrl(String)}）</b>：用于管理员配置的模型推理服务等可信内网端点，
 *         强制限制 {@code http/https} 协议，并严格拦截链路本地（云元数据 {@code 169.254.x.x}）、未指定与多播地址。</li>
 * </ul>
 */
public final class UrlSafetyValidator {

    private static final String HTTP = "http";
    private static final String HTTPS = "https";

    private UrlSafetyValidator() {
    }

    /**
     * 校验非受控外部 URL（严格禁止访问内网、回环与云元数据地址）。
     *
     * @param rawUrl 待校验的原始 URL
     * @return 校验通过后的规范化 {@link URI}
     */
    public static URI validateExternalUrl(String rawUrl) {
        URI uri = parseAndCheckScheme(rawUrl);
        String host = uri.getHost();
        if (isBlockedHostname(host)) {
            throw BusinessException.badRequest("禁止访问受限的内网或本地地址");
        }
        InetAddress[] addresses = resolveHost(host);
        for (InetAddress addr : addresses) {
            if (isDisallowedExternalAddress(addr)) {
                throw BusinessException.badRequest("禁止访问内网、回环或元数据地址");
            }
        }
        return uri;
    }

    /**
     * 校验受控服务端点 URL（允许管理员配置本地/内网推理服务，但强制禁止非 HTTP 协议与云元数据地址）。
     *
     * @param rawUrl 待校验的原始 URL
     * @return 校验通过后的规范化 {@link URI}
     */
    public static URI validateControlledEndpointUrl(String rawUrl) {
        URI uri = parseAndCheckScheme(rawUrl);
        String host = uri.getHost();
        InetAddress[] addresses = resolveHost(host);
        for (InetAddress addr : addresses) {
            if (isMetadataOrInvalidAddress(addr)) {
                throw BusinessException.badRequest("目标地址属于受禁用的元数据或非法网段");
            }
        }
        return uri;
    }

    /**
     * 解析 URL 并校验协议、主机名与端口合法性。
     *
     * @param rawUrl 原始 URL 字符串
     * @return 解析后的 URI
     */
    private static URI parseAndCheckScheme(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw BusinessException.badRequest("目标 URL 不能为空");
        }
        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (IllegalArgumentException ex) {
            throw BusinessException.badRequest("目标 URL 格式非法");
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!HTTP.equalsIgnoreCase(scheme) && !HTTPS.equalsIgnoreCase(scheme))) {
            throw BusinessException.badRequest("仅允许使用 http 或 https 协议");
        }
        if (uri.getUserInfo() != null && !uri.getUserInfo().isBlank()) {
            throw BusinessException.badRequest("目标 URL 不允许携带内嵌认证凭据");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw BusinessException.badRequest("目标 URL 缺少有效主机名");
        }
        return uri;
    }

    /**
     * 判断主机名是否命中本地或云元数据保留域名。
     *
     * @param host 主机名
     * @return 命中禁止域名返回 {@code true}
     */
    private static boolean isBlockedHostname(String host) {
        String lower = host.toLowerCase(Locale.ROOT);
        return "localhost".equals(lower)
                || lower.endsWith(".localhost")
                || lower.endsWith(".local")
                || lower.endsWith(".internal")
                || "metadata.google.internal".equals(lower)
                || "metadata".equals(lower);
    }

    /**
     * 解析主机名对应的全部 IP 地址。
     *
     * @param host 主机名
     * @return 解析结果数组
     */
    private static InetAddress[] resolveHost(String host) {
        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            if (addresses == null || addresses.length == 0) {
                throw BusinessException.badRequest("无法解析目标主机地址");
            }
            return addresses;
        } catch (UnknownHostException ex) {
            throw BusinessException.badRequest("无法解析目标主机地址: " + host);
        }
    }

    /**
     * 检查 IP 是否属于禁止外部请求访问的地址段（回环、私有、链路本地、CGNAT、未指定、多播、IPv6 ULA）。
     *
     * @param addr 待检查 IP 地址
     * @return 禁止访问返回 {@code true}
     */
    private static boolean isDisallowedExternalAddress(InetAddress addr) {
        if (isMetadataOrInvalidAddress(addr) || addr.isLoopbackAddress() || addr.isSiteLocalAddress()) {
            return true;
        }
        byte[] bytes = addr.getAddress();
        if (bytes.length == 4) {
            int b0 = bytes[0] & 0xFF;
            int b1 = bytes[1] & 0xFF;
            // 100.64.0.0/10 (Carrier-Grade NAT / 容器与云内网常用段)
            if (b0 == 100 && (b1 >= 64 && b1 <= 127)) {
                return true;
            }
            // 0.0.0.0/8 ("This" network)
            if (b0 == 0) {
                return true;
            }
        }
        if (addr instanceof Inet6Address) {
            int firstByte = bytes[0] & 0xFF;
            // fc00::/7 (IPv6 Unique Local Address)
            if ((firstByte & 0xFE) == 0xFC) {
                return true;
            }
        }
        return false;
    }

    /**
     * 检查 IP 是否属于云元数据（169.254.0.0/16、fe80::/10）、未指定地址或多播地址。
     *
     * @param addr 待检查 IP 地址
     * @return 禁止访问返回 {@code true}
     */
    private static boolean isMetadataOrInvalidAddress(InetAddress addr) {
        return addr.isLinkLocalAddress()
                || addr.isAnyLocalAddress()
                || addr.isMulticastAddress();
    }
}
