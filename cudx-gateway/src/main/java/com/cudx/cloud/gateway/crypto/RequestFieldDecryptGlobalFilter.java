package com.cudx.cloud.gateway.crypto;

import com.cudx.cloud.common.exception.CommonErrorCode;
import com.cudx.cloud.common.logging.CudxTraceIdConverter;
import com.cudx.cloud.common.security.CryptoHeaderConstants;
import com.cudx.cloud.gateway.filter.SkyWalkingTraceIdGlobalFilter;
import com.cudx.cloud.gateway.handler.GatewayErrorResponseHelper;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.context.MessageSource;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferFactory;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpRequestDecorator;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 网关请求体字段级自动解密全局过滤器：
 * <ol>
 *   <li>仅当请求携带 {@code X-Encrypt-Fields} 请求头且内容类型为 JSON 时生效，对普通请求与流式请求零开销；</li>
 *   <li>根据 {@code X-Encrypt-Fields}（支持逗号分隔与点号嵌套路径，如 {@code oldPassword,newPassword}、{@code credentials.apiKey}）自动解密密文字段；</li>
 *   <li>解密完成后剥离 {@code X-Encrypt-*} 协议头并重写请求体与 {@code Content-Length}，使下游微服务完全无感知。</li>
 * </ol>
 */
@Slf4j
@Component
public class RequestFieldDecryptGlobalFilter implements GlobalFilter, Ordered {

    private final GatewayCryptoProperties properties;
    private final GatewayRsaKeyManager keyManager;
    private final ObjectMapper objectMapper;
    private final MessageSource messageSource;

    /**
     * 构造网关字段级自动解密过滤器（兼容单元测试）。
     *
     * @param properties   网关加解密配置属性
     * @param keyManager   网关 RSA 密钥管理器
     * @param objectMapper Jackson 序列化器
     */
    public RequestFieldDecryptGlobalFilter(
            GatewayCryptoProperties properties,
            GatewayRsaKeyManager keyManager,
            ObjectMapper objectMapper) {
        this(properties, keyManager, objectMapper, null);
    }

    /**
     * 构造网关字段级自动解密过滤器（Spring 自动装配入口，注入多语言消息源）。
     *
     * @param properties            网关加解密配置属性
     * @param keyManager            网关 RSA 密钥管理器
     * @param objectMapper          Jackson 序列化器
     * @param messageSourceProvider 多语言消息源提供者
     */
    @Autowired
    public RequestFieldDecryptGlobalFilter(
            GatewayCryptoProperties properties,
            GatewayRsaKeyManager keyManager,
            ObjectMapper objectMapper,
            ObjectProvider<MessageSource> messageSourceProvider) {
        this.properties = properties;
        this.keyManager = keyManager;
        this.objectMapper = objectMapper;
        this.messageSource = messageSourceProvider != null ? messageSourceProvider.getIfAvailable() : null;
    }

    /**
     * 拦截携带 {@code X-Encrypt-Fields} 的 JSON 请求，解密目标字段后透明转发至下游微服务。
     *
     * @param exchange 当前请求交换上下文
     * @param chain    网关过滤器链
     * @return 异步完成信号
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (!properties.isEnabled()) {
            return chain.filter(exchange);
        }
        ServerHttpRequest request = exchange.getRequest();
        String encryptFieldsHeader = request.getHeaders().getFirst(CryptoHeaderConstants.HEADER_ENCRYPT_FIELDS);
        if (encryptFieldsHeader == null || encryptFieldsHeader.isBlank()) {
            return chain.filter(exchange);
        }

        List<String> fieldPaths = parseFieldPaths(encryptFieldsHeader);
        MediaType contentType = request.getHeaders().getContentType();
        if (fieldPaths.isEmpty() || contentType == null || !MediaType.APPLICATION_JSON.isCompatibleWith(contentType)) {
            return chain.filter(exchange.mutate().request(stripCryptoHeaders(request)).build());
        }

        String keyId = request.getHeaders().getFirst(CryptoHeaderConstants.HEADER_ENCRYPT_KEY_ID);
        return DataBufferUtils.join(request.getBody(), properties.getMaxBodyBytes())
                .switchIfEmpty(Mono.defer(() -> Mono.just(exchange.getResponse().bufferFactory().allocateBuffer(0))))
                .flatMap(dataBuffer -> {
                    byte[] rawBytes = new byte[dataBuffer.readableByteCount()];
                    dataBuffer.read(rawBytes);
                    DataBufferUtils.release(dataBuffer);

                    if (rawBytes.length == 0) {
                        return chain.filter(exchange.mutate().request(stripCryptoHeaders(request)).build());
                    }
                    return decryptJsonBody(rawBytes, fieldPaths, keyId)
                            .flatMap(decryptedBytes -> {
                                ServerHttpRequest mutatedRequest = rebuildRequest(
                                        request, exchange.getResponse().bufferFactory(), decryptedBytes);
                                return chain.filter(exchange.mutate().request(mutatedRequest).build());
                            });
                })
                .onErrorResume(GatewayRsaKeyManager.CryptoDecryptException.class, ex -> {
                    logWarnWithTrace(exchange, "Failed to decrypt request fields: path={}, fields={}, kid={}, reason={}",
                            request.getURI().getPath(), encryptFieldsHeader, keyId, ex.getMessage());
                    return writeDecryptError(exchange);
                });
    }

    /**
     * 解析 JSON 请求体并解密指定路径列表中的所有加密字符串字段。
     *
     * @param rawBytes   原始请求体字节
     * @param fieldPaths 待解密字段路径列表
     * @param keyId      前端回传的公钥标识
     * @return 解密后的 JSON 字节数组
     */
    private Mono<byte[]> decryptJsonBody(byte[] rawBytes, List<String> fieldPaths, String keyId) {
        JsonNode root;
        try {
            root = objectMapper.readTree(rawBytes);
        } catch (Exception ex) {
            return Mono.error(new GatewayRsaKeyManager.CryptoDecryptException("请求体不是合法的 JSON 格式", ex));
        }
        if (!(root instanceof ObjectNode rootObject)) {
            return Mono.just(rawBytes);
        }

        List<FieldTarget> targets = collectTargets(rootObject, fieldPaths);
        if (targets.isEmpty()) {
            return Mono.just(rawBytes);
        }

        return Flux.fromIterable(targets)
                .flatMapSequential(target -> keyManager.decryptValue(target.cipherText(), keyId)
                        .doOnNext(plain -> target.parentNode().put(target.fieldName(), plain)))
                .then(Mono.fromCallable(() -> objectMapper.writeValueAsBytes(rootObject)));
    }

    /**
     * 遍历所有待解密字段路径，定位存在于 JSON 中且值以 {@code ENC:} 开头的目标节点。
     *
     * @param rootObject JSON 根对象
     * @param fieldPaths 字段路径列表（支持点号嵌套）
     * @return 待解密字段目标列表
     */
    private List<FieldTarget> collectTargets(ObjectNode rootObject, List<String> fieldPaths) {
        List<FieldTarget> targets = new ArrayList<>();
        for (String path : fieldPaths) {
            String[] segments = path.split("\\.");
            JsonNode current = rootObject;
            for (int i = 0; i < segments.length - 1; i++) {
                if (current == null || !current.isObject()) {
                    current = null;
                    break;
                }
                current = current.get(segments[i]);
            }
            if (current instanceof ObjectNode parent) {
                String leafField = segments[segments.length - 1];
                JsonNode leafNode = parent.get(leafField);
                if (leafNode != null && leafNode.isString()) {
                    String value = leafNode.asString();
                    if (value != null && value.startsWith(CryptoHeaderConstants.CIPHER_PREFIX)) {
                        targets.add(new FieldTarget(parent, leafField, value));
                    }
                }
            }
        }
        return targets;
    }

    /**
     * 使用解密后的请求体字节构造新的 {@link ServerHttpRequest}，同步更新 {@code Content-Length} 并移除加密协议头。
     *
     * @param original       原始请求
     * @param bufferFactory  缓冲区工厂
     * @param decryptedBytes 解密后的请求体字节
     * @return 包装后的请求对象
     */
    private ServerHttpRequest rebuildRequest(
            ServerHttpRequest original,
            DataBufferFactory bufferFactory,
            byte[] decryptedBytes) {
        HttpHeaders updatedHeaders = new HttpHeaders();
        updatedHeaders.putAll(original.getHeaders());
        updatedHeaders.remove(HttpHeaders.TRANSFER_ENCODING);
        updatedHeaders.remove(CryptoHeaderConstants.HEADER_ENCRYPT_FIELDS);
        updatedHeaders.remove(CryptoHeaderConstants.HEADER_ENCRYPT_KEY_ID);
        updatedHeaders.remove(CryptoHeaderConstants.HEADER_ENCRYPT_ALG);
        updatedHeaders.setContentLength(decryptedBytes.length);

        return new ServerHttpRequestDecorator(original) {
            @Override
            public HttpHeaders getHeaders() {
                return updatedHeaders;
            }

            @Override
            public Flux<DataBuffer> getBody() {
                return Flux.defer(() -> Flux.just(bufferFactory.wrap(decryptedBytes)));
            }
        };
    }

    /**
     * 移除请求头中的传输加密元数据，避免下游微服务重复感知或误处理。
     *
     * @param request 原始入站请求
     * @return 剥离加密头后的新请求
     */
    private ServerHttpRequest stripCryptoHeaders(ServerHttpRequest request) {
        return request.mutate()
                .headers(headers -> {
                    headers.remove(CryptoHeaderConstants.HEADER_ENCRYPT_FIELDS);
                    headers.remove(CryptoHeaderConstants.HEADER_ENCRYPT_KEY_ID);
                    headers.remove(CryptoHeaderConstants.HEADER_ENCRYPT_ALG);
                })
                .build();
    }

    /**
     * 解析逗号分隔的加密字段路径请求头并去重。
     *
     * @param headerValue 请求头原始值
     * @return 去重后的字段路径列表
     */
    private List<String> parseFieldPaths(String headerValue) {
        return Arrays.stream(headerValue.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .distinct()
                .toList();
    }

    /**
     * 写出字段解密失败错误响应并附加密钥失效响应头，提示前端刷新公钥后重试。
     *
     * @param exchange 当前请求交换上下文
     * @return 异步写出完成信号
     */
    private Mono<Void> writeDecryptError(ServerWebExchange exchange) {
        exchange.getResponse().getHeaders().set(CryptoHeaderConstants.HEADER_CRYPTO_KEY_INVALID, "true");
        return GatewayErrorResponseHelper.writeError(
                // 加密字段解密失败，请刷新页面后重试
                exchange, CommonErrorCode.GATEWAY_DECRYPT_FAILED, messageSource, objectMapper);
    }

    /**
     * 临时注入当前请求 TraceId 至 MDC 后输出警告日志，并在结束后清理 MDC。
     *
     * @param exchange 当前请求交换上下文
     * @param format   日志模板
     * @param args     日志参数
     */
    private void logWarnWithTrace(ServerWebExchange exchange, String format, Object... args) {
        String traceId = exchange.getAttribute(SkyWalkingTraceIdGlobalFilter.ATTR_TRACE_ID);
        if (traceId != null && !traceId.isBlank()) {
            MDC.put(CudxTraceIdConverter.MDC_TRACE_ID_KEY, traceId);
        }
        try {
            log.warn(format, args);
        } finally {
            MDC.remove(CudxTraceIdConverter.MDC_TRACE_ID_KEY);
        }
    }

    /**
     * 返回过滤器执行顺序：位于 JWT 鉴权（-100）之后、路由转发之前。
     *
     * @return 过滤器优先级序号
     */
    @Override
    public int getOrder() {
        return -80;
    }

    private record FieldTarget(ObjectNode parentNode, String fieldName, String cipherText) {
    }
}
