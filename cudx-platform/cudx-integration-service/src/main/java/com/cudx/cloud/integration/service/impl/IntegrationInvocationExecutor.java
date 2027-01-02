package com.cudx.cloud.integration.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeResponse;
import com.cudx.cloud.api.integration.enums.IntegrationCallerModule;
import com.cudx.cloud.api.integration.enums.IntegrationProtocol;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.audit.AuditSanitizer;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.JsonSupport;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.integration.config.IntegrationSecurityProperties;
import com.cudx.cloud.integration.dto.IntegrationLogQuery;
import com.cudx.cloud.integration.engine.AuthResolver;
import com.cudx.cloud.integration.engine.IntegrationGuardService;
import com.cudx.cloud.integration.engine.ProtocolAdapter;
import com.cudx.cloud.integration.engine.ProtocolExecutionContext;
import com.cudx.cloud.integration.engine.ProtocolExecutionResult;
import com.cudx.cloud.integration.engine.SecretCryptoService;
import com.cudx.cloud.integration.entity.IntEndpointEntity;
import com.cudx.cloud.integration.entity.IntInvokeLogEntity;
import com.cudx.cloud.integration.entity.IntSystemEntity;
import com.cudx.cloud.integration.enums.IntegrationErrorCode;
import com.cudx.cloud.integration.mapper.IntInvokeLogMapper;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 外部协议调用执行、脱敏日志落库与安全重放编排器。
 */
@Slf4j
final class IntegrationInvocationExecutor {

    private final IntInvokeLogMapper logMapper;
    private final SecretCryptoService cryptoService;
    private final AuthResolver authResolver;
    private final List<ProtocolAdapter> protocolAdapters;
    private final IntegrationSecurityProperties securityProperties;
    private final IntegrationGuardService guardService;
    private final ControlledWriteActionVerifier controlledWriteVerifier;
    private final ObjectMapper objectMapper;

    /**
     * 协议执行协作者依赖集合。
     *
     * @param logMapper               调用日志数据访问接口
     * @param cryptoService           敏感配置加解密与脱敏服务
     * @param authResolver            鉴权解析器
     * @param protocolAdapters        多协议适配器列表
     * @param securityProperties      集成安全配置
     * @param guardService            熔断与限流守卫服务
     * @param controlledWriteVerifier 受控写凭据校验器
     * @param objectMapper            Jackson 对象映射器
     */
    record Dependencies(
            IntInvokeLogMapper logMapper,
            SecretCryptoService cryptoService,
            AuthResolver authResolver,
            List<ProtocolAdapter> protocolAdapters,
            IntegrationSecurityProperties securityProperties,
            IntegrationGuardService guardService,
            ControlledWriteActionVerifier controlledWriteVerifier,
            ObjectMapper objectMapper
    ) {
    }

    /**
     * 构造方法，注入协议执行与日志落库所需依赖。
     *
     * @param deps 协议执行协作者依赖集合
     */
    IntegrationInvocationExecutor(Dependencies deps) {
        this.logMapper = deps.logMapper();
        this.cryptoService = deps.cryptoService();
        this.authResolver = deps.authResolver();
        this.protocolAdapters = deps.protocolAdapters();
        this.securityProperties = deps.securityProperties();
        this.guardService = deps.guardService();
        this.controlledWriteVerifier = deps.controlledWriteVerifier();
        this.objectMapper = deps.objectMapper();
    }

    /**
     * 分页查询当前用户数据权限范围内的外部调用日志。
     *
     * @param user  当前用户上下文
     * @param query 日志查询条件
     * @return 调用日志分页结果
     */
    PageResult<IntInvokeLogEntity> pageLogs(UserContext user, IntegrationLogQuery query) {
        String tenantId = IntegrationDataScopeSupport.normalizeTenant(user.tenantId());
        LambdaQueryWrapper<IntInvokeLogEntity> wrapper = new LambdaQueryWrapper<IntInvokeLogEntity>()
                .eq(IntInvokeLogEntity::getTenantId, tenantId)
                .orderByDesc(IntInvokeLogEntity::getCreatedAt);
        if (query.protocol() != null && !query.protocol().isBlank()) {
            wrapper.eq(IntInvokeLogEntity::getProtocol, query.protocol().trim().toUpperCase(Locale.ROOT));
        }
        if (query.callerModule() != null && !query.callerModule().isBlank()) {
            wrapper.eq(IntInvokeLogEntity::getCallerModule, query.callerModule().trim().toUpperCase(Locale.ROOT));
        }
        if (query.success() != null) {
            wrapper.eq(IntInvokeLogEntity::getSuccess, query.success());
        }
        if (query.keyword() != null && !query.keyword().isBlank()) {
            String kw = query.keyword().trim();
            wrapper.and(w -> w.like(IntInvokeLogEntity::getSystemCode, kw)
                    .or()
                    .like(IntInvokeLogEntity::getEndpointCode, kw)
                    .or()
                    .like(IntInvokeLogEntity::getEndpointName, kw)
                    .or()
                    .like(IntInvokeLogEntity::getRequestUrl, kw));
        }
        IntegrationDataScopeSupport.applyDataScope(
                user, wrapper, IntInvokeLogEntity::getOrgId, IntInvokeLogEntity::getCreatedBy);
        Page<IntInvokeLogEntity> page = logMapper.selectPage(
                new Page<>(query.safePageNum(), query.safePageSize()), wrapper);
        return PageResult.of(page.getRecords(), page.getTotal(), query.safePageNum(), query.safePageSize());
    }

    /**
     * 校验历史调用日志的权限与安全重放三态条件，并构造待重放的调用请求。
     *
     * @param user  当前用户上下文
     * @param logId 历史调用日志 ID
     * @return 可安全重放的调用请求
     */
    IntegrationInvokeRequest buildRetryRequest(UserContext user, UUID logId) {
        String tenantId = IntegrationDataScopeSupport.normalizeTenant(user.tenantId());
        IntInvokeLogEntity oldLog = logMapper.selectOne(
                new LambdaQueryWrapper<IntInvokeLogEntity>()
                        .eq(IntInvokeLogEntity::getTenantId, tenantId)
                        .eq(IntInvokeLogEntity::getId, logId)
        );
        if (oldLog == null) {
            // 调用日志不存在
            throw BusinessException.of(IntegrationErrorCode.INVOKE_LOG_NOT_FOUND);
        }
        DataScopeValidator.assertCanAccess(oldLog.getOrgId(), oldLog.getCreatedBy());
        Map<String, Object> params = JsonSupport.readMap(objectMapper, oldLog.getRequestParams());
        // 三态校验（INT-01）：历史旧日志（NULL 未知态）保留保守拦截；新日志仅在明确未脱敏且无额外请求头时允许直接重放
        if (Boolean.TRUE.equals(oldLog.getSanitizedFlag())) {
            // 原调用日志中包含已脱敏的敏感参数，禁止直接重放；请在接口调试页补齐参数后重新调用
            throw BusinessException.of(IntegrationErrorCode.REPLAY_MASKED_PARAMS_FORBIDDEN);
        }
        if (oldLog.getSanitizedFlag() == null) {
            // 历史调用日志未记录参数脱敏状态，出于安全原因禁止直接重放；请在接口调试页核对参数后重新调用
            throw BusinessException.of(IntegrationErrorCode.REPLAY_LEGACY_UNKNOWN_MASK_FORBIDDEN);
        }
        if (Boolean.TRUE.equals(oldLog.getHasExtraHeaders()) || oldLog.getHasExtraHeaders() == null) {
            // 原调用包含未持久化的额外请求头（或历史日志状态未知），请在接口调试页补齐请求头后重新调用
            throw BusinessException.of(IntegrationErrorCode.REPLAY_EXTRA_HEADERS_FORBIDDEN);
        }
        return new IntegrationInvokeRequest(
                tenantId,
                oldLog.getEndpointCode(),
                IntegrationCallerModule.RETRY.name(),
                oldLog.getCallerRefId(),
                params,
                Map.of()
        );
    }

    /**
     * 统一执行外部协议调用并落库脱敏后的调用日志（包含受控写校验、熔断守卫、鉴权解析与协议分发）。
     *
     * @param system   外部系统实体
     * @param endpoint 外部接口实体
     * @param request  外部接口调用请求
     * @param operator 操作人标识
     * @return 外部接口调用响应
     */
    IntegrationInvokeResponse executeAndLog(
            IntSystemEntity system,
            IntEndpointEntity endpoint,
            IntegrationInvokeRequest request,
            String operator
    ) {
        // Wave 1 G1 服务端唯一写入口收口：在发送任何真实外部请求前统一校验受控写凭据（覆盖调试/重放/内部调用）
        Map<String, String> outboundExtraHeaders = controlledWriteVerifier.verifyAndSanitize(system, endpoint, request);

        guardService.checkAllowed(system.getTenantId(), system.getId(), system.getSystemName());

        IntegrationProtocol protocol = IntegrationProtocol.parseOrDefault(endpoint.getProtocol());
        ProtocolAdapter adapter = protocolAdapters.stream()
                .filter(a -> a.supports(protocol))
                .findFirst()
                // 暂不支持的协议类型：{0}
                .orElseThrow(() -> BusinessException.of(IntegrationErrorCode.PROTOCOL_UNSUPPORTED, protocol));

        ProtocolExecutionResult execResult;
        Set<String> authQueryKeys = Set.of();
        try {
            AuthResolver.ResolvedAuth auth = authResolver.resolve(system);
            authQueryKeys = auth.queryParams() != null ? auth.queryParams().keySet() : Set.of();
            ProtocolExecutionContext ctx = new ProtocolExecutionContext(
                    system, endpoint, auth,
                    request.params() != null ? request.params() : Map.of(),
                    outboundExtraHeaders
            );
            execResult = adapter.execute(ctx);
            boolean transportHealthy = execResult.statusCode() > 0 && execResult.statusCode() < 500;
            guardService.recordOutcome(system.getTenantId(), system.getId(), transportHealthy);
        } catch (BusinessException ex) {
            execResult = new ProtocolExecutionResult(
                    false, 0, system.getBaseUrl(), endpoint.getHttpMethod(),
                    Map.of(), "", "", Map.of(),
                    ex.getMessage(), 0L
            );
        } catch (Exception ex) {
            guardService.recordOutcome(system.getTenantId(), system.getId(), false);
            log.warn("协议调用前置准备失败: endpointCode={}, reason={}", endpoint.getEndpointCode(), ex.getMessage());
            execResult = new ProtocolExecutionResult(
                    false, 0, system.getBaseUrl(), endpoint.getHttpMethod(),
                    Map.of(), "", "", Map.of(),
                    "外部接口鉴权或调用准备失败", 0L
            );
        }

        UUID logId = persistInvokeLog(
                new LogPersistCommand(system, endpoint, request, protocol, execResult, authQueryKeys, operator));
        String boundedReturnBody = truncate(execResult.responseBody(), securityProperties.getMaxReturnBodyChars());
        return new IntegrationInvokeResponse(
                logId,
                execResult.success(),
                execResult.statusCode(),
                protocol,
                execResult.durationMs(),
                boundedReturnBody,
                execResult.extractedData(),
                execResult.errorMessage()
        );
    }

    /**
     * 调用日志持久化命令。
     *
     * @param system        外部系统实体
     * @param endpoint      外部接口实体
     * @param request       调用请求
     * @param protocol      协议枚举
     * @param execResult    协议执行结果
     * @param authQueryKeys 鉴权查询参数键集合
     * @param operator      操作人标识
     */
    private record LogPersistCommand(
            IntSystemEntity system,
            IntEndpointEntity endpoint,
            IntegrationInvokeRequest request,
            IntegrationProtocol protocol,
            ProtocolExecutionResult execResult,
            Set<String> authQueryKeys,
            String operator
    ) {
    }

    /**
     * 对调用结果执行脱敏、截断并落库调用日志记录。
     *
     * @param cmd 日志持久化命令
     * @return 新落库的日志主键 ID
     */
    private UUID persistInvokeLog(LogPersistCommand cmd) {
        IntSystemEntity system = cmd.system();
        IntEndpointEntity endpoint = cmd.endpoint();
        IntegrationInvokeRequest request = cmd.request();
        ProtocolExecutionResult execResult = cmd.execResult();

        UUID logId = UuidV7Util.nextId();
        UserContext currentUser = UserContextHolder.get();
        UUID logOrgId = endpoint.getOrgId() != null ? endpoint.getOrgId()
                : (system.getOrgId() != null ? system.getOrgId()
                : (currentUser != null ? currentUser.activeOrgUuid() : null));

        // 落库前对 URL 敏感查询参数、请求头、请求体、响应体及提取结果统一执行脱敏与长度截断
        String maskedUrl = cryptoService.maskUrlQueryParams(execResult.requestUrl(), cmd.authQueryKeys());
        String sanitizedRequestBody = sanitizeJsonOrTruncate(execResult.requestBody(), 20000);
        String sanitizedResponseBody = sanitizeJsonOrTruncate(execResult.responseBody(), 30000);
        Map<String, Object> sanitizedParams = AuditSanitizer.sanitizeMap(
                request.params() != null ? request.params() : Map.of());
        Map<String, Object> sanitizedExtracted = AuditSanitizer.sanitizeMap(
                execResult.extractedData() != null ? execResult.extractedData() : Map.of());

        IntInvokeLogEntity logEntity = new IntInvokeLogEntity();
        logEntity.setId(logId);
        logEntity.setTenantId(system.getTenantId());
        logEntity.setOrgId(logOrgId);
        logEntity.setSystemId(system.getId());
        logEntity.setSystemCode(system.getSystemCode());
        logEntity.setEndpointId(endpoint.getId());
        logEntity.setEndpointCode(endpoint.getEndpointCode());
        logEntity.setEndpointName(endpoint.getEndpointName());
        logEntity.setProtocol(cmd.protocol().name());
        logEntity.setCallerModule(request.callerModule() != null && !request.callerModule().isBlank()
                ? request.callerModule().trim().toUpperCase(Locale.ROOT)
                : IntegrationCallerModule.INTERNAL.name());
        logEntity.setCallerRefId(request.callerRefId() != null ? request.callerRefId() : "");
        logEntity.setRequestUrl(truncate(maskedUrl, 1000));
        logEntity.setHttpMethod(execResult.httpMethod() != null ? execResult.httpMethod() : "POST");
        logEntity.setRequestHeaders(writeJsonSafe(cryptoService.maskHeaders(execResult.requestHeaders())));
        logEntity.setRequestBody(sanitizedRequestBody);
        String rawParamsJson = writeJsonSafe(request.params() != null ? request.params() : Map.of());
        String sanitizedParamsJson = writeJsonSafe(sanitizedParams);
        boolean paramsSanitized = !Objects.equals(rawParamsJson, sanitizedParamsJson);
        boolean extraHeadersPresent = request.extraHeaders() != null && !request.extraHeaders().isEmpty();

        logEntity.setRequestParams(sanitizedParamsJson);
        logEntity.setStatusCode(execResult.statusCode());
        logEntity.setResponseBody(sanitizedResponseBody);
        logEntity.setExtractedData(writeJsonSafe(sanitizedExtracted));
        logEntity.setSuccess(execResult.success());
        logEntity.setErrorMessage(truncate(execResult.errorMessage(), 2000));
        logEntity.setDurationMs(execResult.durationMs());
        logEntity.setSanitizedFlag(paramsSanitized);
        logEntity.setHasExtraHeaders(extraHeadersPresent);
        if (cmd.operator() != null && !cmd.operator().isBlank()) {
            logEntity.setCreatedBy(cmd.operator());
        }
        logMapper.insert(logEntity);
        return logId;
    }

    /**
     * 将对象安全序列化为 JSON 字符串。
     *
     * @param value 待序列化对象
     * @return JSON 字符串
     */
    private String writeJsonSafe(Object value) {
        return JsonSupport.toJson(objectMapper, value);
    }

    /**
     * 对可能包含敏感字段的 JSON 报文执行递归脱敏并按最大长度截断；非标准 JSON 直接截断。
     *
     * @param raw    原始报文文本
     * @param maxLen 最大保留字符数
     * @return 脱敏截断后的安全文本
     */
    private String sanitizeJsonOrTruncate(String raw, int maxLen) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String trimmed = raw.trim();
        // 仅对体量可控的标准 JSON 对象执行解析脱敏，避免超大非结构化报文触发高内存开销
        if (trimmed.startsWith("{") && trimmed.length() <= maxLen * 2) {
            try {
                Map<String, Object> parsed = objectMapper.readValue(
                        trimmed, new TypeReference<LinkedHashMap<String, Object>>() {});
                return truncate(writeJsonSafe(AuditSanitizer.sanitizeMap(parsed)), maxLen);
            } catch (Exception ex) {
                log.debug("报文非标准 JSON 对象，跳过结构化脱敏直接截断: reason={}", ex.getMessage());
            }
        }
        return truncate(raw, maxLen);
    }

    /**
     * 按最大长度截断字符串并在超长时追加截断标识。
     *
     * @param s      原始字符串
     * @param maxLen 最大保留字符数
     * @return 截断后的字符串
     */
    private String truncate(String s, int maxLen) {
        if (s == null) {
            return "";
        }
        return s.length() <= maxLen ? s : s.substring(0, maxLen) + "...(truncated)";
    }
}
