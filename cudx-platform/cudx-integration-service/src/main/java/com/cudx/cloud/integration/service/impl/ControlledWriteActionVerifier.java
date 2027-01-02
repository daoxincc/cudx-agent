package com.cudx.cloud.integration.service.impl;

import com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest;
import com.cudx.cloud.api.integration.enums.IntegrationCallerModule;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.ControlledActionTokenSigner;
import com.cudx.cloud.common.util.JsonSupport;
import com.cudx.cloud.integration.config.IntegrationSecurityProperties;
import com.cudx.cloud.integration.entity.IntEndpointEntity;
import com.cudx.cloud.integration.entity.IntSystemEntity;
import com.cudx.cloud.integration.enums.IntegrationErrorCode;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 受控写端点执行凭据校验与内部保留头清洗器。
 * <p>
 * 在真实发送外部请求前统一校验受控写通道隔离、HMAC 执行令牌与参数摘要，
 * 并在校验通过后剔除内部保留签名头，防止敏感凭据透传给外部系统。
 */
final class ControlledWriteActionVerifier {

    /** 仅用于校验受控动作，禁止透传到外部系统。 */
    private static final List<String> CONTROLLED_ACTION_RESERVED_HEADERS = List.of(
            ControlledActionTokenSigner.HEADER_ACTION_ID,
            ControlledActionTokenSigner.HEADER_ACTION_TOKEN,
            ControlledActionTokenSigner.HEADER_PARAMS_HASH,
            ControlledActionTokenSigner.HEADER_EXPIRES_AT
    );

    private final IntegrationSecurityProperties securityProperties;
    private final ObjectMapper objectMapper;

    /**
     * 构造方法，注入集成安全配置与 JSON 序列化器。
     *
     * @param securityProperties 集成安全配置属性
     * @param objectMapper       Jackson 对象映射器
     */
    ControlledWriteActionVerifier(IntegrationSecurityProperties securityProperties, ObjectMapper objectMapper) {
        this.securityProperties = securityProperties;
        this.objectMapper = objectMapper;
    }

    /**
     * 受控写请求头解析结果。
     *
     * @param reservedHeaders 校验通过的内部签名保留头映射（键为标准头名，值为去除前后空白的非空值或 {@code null}）
     * @param outboundHeaders 剔除全部内部签名保留头后的出站业务透传头映射
     */
    private record ParsedControlledHeaders(
            Map<String, String> reservedHeaders,
            Map<String, String> outboundHeaders
    ) {
    }

    /**
     * 校验受控写端点的执行凭据与普通端点的受控通道/内部保留头隔离（覆盖调试、日志重放、内部调用等全部写路径），
     * 并在校验通过后剔除内部签名请求头，防止泄露给外部系统。
     *
     * @param system   外部系统实体
     * @param endpoint 外部接口实体
     * @param request  外部接口调用请求
     * @return 剔除内部签名请求头后的出站附加请求头映射
     */
    Map<String, String> verifyAndSanitize(
            IntSystemEntity system,
            IntEndpointEntity endpoint,
            IntegrationInvokeRequest request
    ) {
        Map<String, String> rawHeaders = request.extraHeaders() != null ? request.extraHeaders() : Map.of();
        boolean controlledCaller = request.callerModule() != null && IntegrationCallerModule.CONTROLLED_ACTION.name()
                .equalsIgnoreCase(request.callerModule().trim().strip());
        boolean controlledEndpoint = Boolean.TRUE.equals(endpoint.getControlledWriteAction());
        // 审批后端点配置可能发生变化，两个方向的通道不匹配均须拒绝。
        ParsedControlledHeaders parsedHeaders = parseControlledHeaders(rawHeaders);
        if (controlledCaller != controlledEndpoint
                || (!controlledEndpoint && !parsedHeaders.reservedHeaders().isEmpty())) {
            // 受控写端点禁止通过调试、重放或普通内部通道直接调用，必须走受控审批动作执行入口
            throw BusinessException.of(IntegrationErrorCode.CONTROLLED_WRITE_DIRECT_FORBIDDEN);
        }
        if (!controlledEndpoint) {
            return parsedHeaders.outboundHeaders();
        }
        String secret = securityProperties.resolveControlledActionSecret();
        if (secret.isBlank()) {
            // 受控写端点验签密钥未配置，已默认拒绝执行
            throw BusinessException.of(IntegrationErrorCode.CONTROLLED_WRITE_SECRET_MISSING);
        }
        String actionId = parsedHeaders.reservedHeaders().get(ControlledActionTokenSigner.HEADER_ACTION_ID);
        String token = parsedHeaders.reservedHeaders().get(ControlledActionTokenSigner.HEADER_ACTION_TOKEN);
        String headerParamsHash = parsedHeaders.reservedHeaders().get(ControlledActionTokenSigner.HEADER_PARAMS_HASH);
        String expiresAtRaw = parsedHeaders.reservedHeaders().get(ControlledActionTokenSigner.HEADER_EXPIRES_AT);
        if (actionId == null || token == null || headerParamsHash == null || expiresAtRaw == null) {
            // 缺少受控写动作执行凭据头，拒绝执行外部写入
            throw BusinessException.of(IntegrationErrorCode.CONTROLLED_WRITE_HEADERS_MISSING);
        }
        // 受控调用日志必须与已签名的动作关联，不能接受另一个动作的引用。
        if (!actionId.equals(request.callerRefId())) {
            // 受控写动作执行凭据验签失败或已过期，拒绝执行外部写入
            throw BusinessException.of(IntegrationErrorCode.CONTROLLED_WRITE_TOKEN_INVALID);
        }
        long expiresAtEpochSec;
        try {
            expiresAtEpochSec = Long.parseLong(expiresAtRaw.trim());
        } catch (NumberFormatException ex) {
            // 受控写动作执行凭据过期时间格式非法，拒绝执行外部写入
            throw BusinessException.of(IntegrationErrorCode.CONTROLLED_WRITE_EXPIRY_INVALID);
        }
        Map<String, Object> safeParams = request.params() != null ? request.params() : Map.of();
        String canonicalJson = JsonSupport.toJson(objectMapper, ControlledActionTokenSigner.canonicalizeValue(safeParams));
        String computedParamsHash = ControlledActionTokenSigner.sha256Hex(canonicalJson);
        if (!computedParamsHash.equalsIgnoreCase(headerParamsHash.trim())) {
            // 受控写动作参数摘要不匹配（参数可能被篡改），拒绝执行外部写入
            throw BusinessException.of(IntegrationErrorCode.CONTROLLED_WRITE_PARAMS_DIGEST_MISMATCH);
        }
        ControlledActionTokenSigner.TokenPayload payload = new ControlledActionTokenSigner.TokenPayload(
                system.getTenantId(),
                actionId.trim(),
                endpoint.getEndpointCode(),
                computedParamsHash,
                expiresAtEpochSec
        );
        if (!ControlledActionTokenSigner.verifyNow(secret, payload, token)) {
            // 受控写动作执行凭据验签失败或已过期，拒绝执行外部写入
            throw BusinessException.of(IntegrationErrorCode.CONTROLLED_WRITE_TOKEN_INVALID);
        }
        return parsedHeaders.outboundHeaders();
    }

    /**
     * 统一分离内部签名头和外部业务头，重名或带空白的保留头一律拒绝。
     *
     * @param rawHeaders 原始请求头
     * @return 按用途分离后的请求头
     */
    private ParsedControlledHeaders parseControlledHeaders(Map<String, String> rawHeaders) {
        Map<String, String> reserved = new LinkedHashMap<>();
        Map<String, String> outbound = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : rawHeaders.entrySet()) {
            String rawKey = entry.getKey();
            if (rawKey == null) {
                continue;
            }
            String trimmedKey = rawKey.trim().strip();
            String canonicalKey = CONTROLLED_ACTION_RESERVED_HEADERS.stream()
                    .filter(trimmedKey::equalsIgnoreCase)
                    .findFirst()
                    .orElse(null);
            if (canonicalKey == null) {
                outbound.put(rawKey, entry.getValue());
                continue;
            }
            if (!rawKey.equals(trimmedKey) || reserved.containsKey(canonicalKey)) {
                // 受控写动作执行凭据验签失败或已过期，拒绝执行外部写入
                throw BusinessException.of(IntegrationErrorCode.CONTROLLED_WRITE_TOKEN_INVALID);
            }
            String value = entry.getValue();
            reserved.put(canonicalKey, value == null || value.isBlank() ? null : value.trim());
        }
        return new ParsedControlledHeaders(reserved, outbound);
    }
}
