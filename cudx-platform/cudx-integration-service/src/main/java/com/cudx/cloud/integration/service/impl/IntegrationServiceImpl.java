package com.cudx.cloud.integration.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import com.cudx.cloud.api.integration.dto.IntegrationEndpointSummary;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeResponse;
import com.cudx.cloud.api.integration.enums.IntegrationAuthType;
import com.cudx.cloud.api.integration.enums.IntegrationCallerModule;
import com.cudx.cloud.api.integration.enums.IntegrationProtocol;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.audit.AuditSanitizer;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.integration.enums.IntegrationEnableStatus;
import com.cudx.cloud.integration.enums.IntegrationErrorCode;
import com.cudx.cloud.common.security.ControlledActionTokenSigner;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.SafeOutboundHttpClient;
import com.cudx.cloud.common.security.UrlSafetyValidator;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.JsonSupport;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.integration.config.IntegrationSecurityProperties;
import com.cudx.cloud.integration.dto.EndpointDebugRequest;
import com.cudx.cloud.integration.dto.IntegrationEndpointQuery;
import com.cudx.cloud.integration.dto.IntegrationEndpointSaveRequest;
import com.cudx.cloud.integration.dto.IntegrationLogQuery;
import com.cudx.cloud.integration.dto.IntegrationSystemSaveRequest;
import com.cudx.cloud.integration.dto.IntegrationSystemVO;
import com.cudx.cloud.integration.engine.AuthResolver;
import com.cudx.cloud.integration.engine.IntegrationGuardService;
import com.cudx.cloud.integration.engine.ProtocolAdapter;
import com.cudx.cloud.integration.engine.ProtocolExecutionContext;
import com.cudx.cloud.integration.engine.ProtocolExecutionResult;
import com.cudx.cloud.integration.engine.SecretCryptoService;
import com.cudx.cloud.integration.engine.TemplateRenderUtil;
import com.cudx.cloud.integration.entity.IntEndpointEntity;
import com.cudx.cloud.integration.entity.IntInvokeLogEntity;
import com.cudx.cloud.integration.entity.IntSystemEntity;
import com.cudx.cloud.integration.mapper.IntEndpointMapper;
import com.cudx.cloud.integration.mapper.IntInvokeLogMapper;
import com.cudx.cloud.integration.mapper.IntSystemMapper;
import com.cudx.cloud.integration.service.IntegrationService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 外部接口管理与多协议集成中心核心实现。
 */
@Slf4j
@Service
public class IntegrationServiceImpl implements IntegrationService {

    /** 仅用于校验受控动作，禁止透传到外部系统。 */
    private static final List<String> CONTROLLED_ACTION_RESERVED_HEADERS = List.of(
            ControlledActionTokenSigner.HEADER_ACTION_ID, ControlledActionTokenSigner.HEADER_ACTION_TOKEN,
            ControlledActionTokenSigner.HEADER_PARAMS_HASH, ControlledActionTokenSigner.HEADER_EXPIRES_AT);

    private final IntSystemMapper systemMapper;
    private final IntEndpointMapper endpointMapper;
    private final IntInvokeLogMapper logMapper;
    private final SecretCryptoService cryptoService;
    private final AuthResolver authResolver;
    private final List<ProtocolAdapter> protocolAdapters;
    private final IntegrationSecurityProperties securityProperties;
    private final IntegrationGuardService guardService;
    private final SafeOutboundHttpClient safeHttpClient;
    private final ObjectMapper objectMapper;

    public IntegrationServiceImpl(
            IntSystemMapper systemMapper,
            IntEndpointMapper endpointMapper,
            IntInvokeLogMapper logMapper,
            SecretCryptoService cryptoService,
            AuthResolver authResolver,
            List<ProtocolAdapter> protocolAdapters,
            IntegrationSecurityProperties securityProperties,
            IntegrationGuardService guardService,
            ObjectMapper objectMapper
    ) {
        this.systemMapper = systemMapper;
        this.endpointMapper = endpointMapper;
        this.logMapper = logMapper;
        this.cryptoService = cryptoService;
        this.authResolver = authResolver;
        this.protocolAdapters = protocolAdapters;
        this.securityProperties = securityProperties;
        this.guardService = guardService;
        this.safeHttpClient = new SafeOutboundHttpClient();
        this.objectMapper = objectMapper;
    }

    @Override
    public List<IntegrationSystemVO> listSystems(UserContext user, String keyword) {
        String tenantId = normalizeTenant(user.tenantId());
        LambdaQueryWrapper<IntSystemEntity> wrapper = new LambdaQueryWrapper<IntSystemEntity>()
                .eq(IntSystemEntity::getTenantId, tenantId)
                .orderByAsc(IntSystemEntity::getCreatedAt);
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            wrapper.and(w -> w.like(IntSystemEntity::getSystemCode, kw)
                    .or()
                    .like(IntSystemEntity::getSystemName, kw)
                    .or()
                    .like(IntSystemEntity::getBaseUrl, kw));
        }
        List<IntSystemEntity> systems = systemMapper.selectList(wrapper).stream()
                .filter(sys -> isVisibleToUser(user, sys.getOrgId(), sys.getCreatedBy()))
                .toList();
        List<IntEndpointEntity> endpoints = endpointMapper.selectList(
                new LambdaQueryWrapper<IntEndpointEntity>().eq(IntEndpointEntity::getTenantId, tenantId)
        );
        Map<UUID, Long> countMap = new LinkedHashMap<>();
        for (IntEndpointEntity ep : endpoints) {
            countMap.merge(ep.getSystemId(), 1L, Long::sum);
        }
        List<IntegrationSystemVO> result = new ArrayList<>(systems.size());
        for (IntSystemEntity sys : systems) {
            result.add(toSystemVO(sys, countMap.getOrDefault(sys.getId(), 0L)));
        }
        return result;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("创建外部系统连接器")
    public IntegrationSystemVO createSystem(UserContext user, IntegrationSystemSaveRequest req) {
        validateSystemRequest(req);
        String tenantId = normalizeTenant(user.tenantId());
        String code = req.systemCode().trim();
        Long exists = systemMapper.selectCount(
                new LambdaQueryWrapper<IntSystemEntity>()
                        .eq(IntSystemEntity::getTenantId, tenantId)
                        .eq(IntSystemEntity::getSystemCode, code)
        );
        if (exists != null && exists > 0) {
            // 外部系统编码已存在：{0}
            throw BusinessException.of(IntegrationErrorCode.SYSTEM_CODE_EXISTS, code);
        }

        OffsetDateTime now = OffsetDateTime.now();
        IntSystemEntity entity = new IntSystemEntity();
        entity.setId(UuidV7Util.nextId());
        entity.setTenantId(tenantId);
        entity.setOrgId(DataScopeValidator.resolveWritableOrgId(null));
        entity.setSystemCode(code);
        entity.setSystemName(req.systemName().trim());
        entity.setBaseUrl(req.baseUrl().trim());
        entity.setDefaultProtocol(IntegrationProtocol.parseOrDefault(req.defaultProtocol()).name());
        entity.setAuthType(IntegrationAuthType.parseOrDefault(req.authType()).name());
        entity.setAuthConfigEnc(cryptoService.encryptConfig(cryptoService.mergeSecretFields(Map.of(), req.authConfig())));
        entity.setTimeoutMs(clampTimeoutMs(req.timeoutMs(), 15_000));
        entity.setDescription(req.description() != null ? req.description().trim() : "");
        entity.setStatus(normalizeStatus(req.status()));
        entity.setDeleted(false);
        systemMapper.insert(entity);
        return toSystemVO(entity, 0L);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("更新外部系统连接器")
    public IntegrationSystemVO updateSystem(UserContext user, UUID id, IntegrationSystemSaveRequest req) {
        validateSystemRequest(req);
        String tenantId = normalizeTenant(user.tenantId());
        IntSystemEntity existing = requireSystem(tenantId, id);
        DataScopeValidator.assertCanAccess(existing.getOrgId(), existing.getCreatedBy());

        String code = req.systemCode().trim();
        Long dup = systemMapper.selectCount(
                new LambdaQueryWrapper<IntSystemEntity>()
                        .eq(IntSystemEntity::getTenantId, tenantId)
                        .eq(IntSystemEntity::getSystemCode, code)
                        .ne(IntSystemEntity::getId, id)
        );
        if (dup != null && dup > 0) {
            // 外部系统编码已被其他记录占用：{0}
            throw BusinessException.of(IntegrationErrorCode.SYSTEM_CODE_OCCUPIED, code);
        }

        Map<String, Object> oldPlain = cryptoService.decryptConfig(existing.getAuthConfigEnc());
        // 同一主机也可能以不同路径隔离环境，不能只比较主机名。
        IntegrationAuthType authType = IntegrationAuthType.parseOrDefault(req.authType());
        Map<String, Object> incoming = req.authConfig() == null ? Map.of() : req.authConfig();
        boolean sameTarget = Objects.equals(existing.getBaseUrl(), req.baseUrl().trim())
                && authType.name().equals(existing.getAuthType())
                && (authType != IntegrationAuthType.OAUTH2_CLIENT
                    || (Objects.equals(oldPlain.get("tokenUrl"), incoming.get("tokenUrl"))
                        && Objects.equals(oldPlain.get("clientId"), incoming.get("clientId"))));
        Map<String, Object> mergedPlain = cryptoService.mergeSecretFields(sameTarget ? oldPlain : Map.of(), incoming);

        existing.setSystemCode(code);
        existing.setSystemName(req.systemName().trim());
        existing.setBaseUrl(req.baseUrl().trim());
        existing.setDefaultProtocol(IntegrationProtocol.parseOrDefault(req.defaultProtocol()).name());
        existing.setAuthType(authType.name());
        existing.setAuthConfigEnc(cryptoService.encryptConfig(mergedPlain));
        existing.setTimeoutMs(clampTimeoutMs(req.timeoutMs(), 15_000));
        existing.setDescription(req.description() != null ? req.description().trim() : "");
        existing.setStatus(normalizeStatus(req.status()));
        systemMapper.updateById(existing);
        authResolver.evictToken(id);

        Long epCount = endpointMapper.selectCount(
                new LambdaQueryWrapper<IntEndpointEntity>()
                        .eq(IntEndpointEntity::getTenantId, tenantId)
                        .eq(IntEndpointEntity::getSystemId, id)
        );
        return toSystemVO(existing, epCount != null ? epCount : 0L);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("删除外部系统连接器")
    public void deleteSystem(UserContext user, UUID id) {
        String tenantId = normalizeTenant(user.tenantId());
        IntSystemEntity existing = requireSystem(tenantId, id);
        DataScopeValidator.assertCanAccess(existing.getOrgId(), existing.getCreatedBy());
        Long epCount = endpointMapper.selectCount(
                new LambdaQueryWrapper<IntEndpointEntity>()
                        .eq(IntEndpointEntity::getTenantId, tenantId)
                        .eq(IntEndpointEntity::getSystemId, id)
        );
        if (epCount != null && epCount > 0) {
            // 该外部系统下仍存在 {0} 个接口定义，请先删除对应接口
            throw BusinessException.of(IntegrationErrorCode.SYSTEM_HAS_ENDPOINTS, epCount);
        }
        systemMapper.deleteById(id);
        authResolver.evictToken(id);
    }

    @Override
    public Map<String, Object> testSystemConnection(UserContext user, UUID id) {
        IntSystemEntity system = requireSystem(normalizeTenant(user.tenantId()), id);
        DataScopeValidator.assertCanAccess(system.getOrgId(), system.getCreatedBy());
        authResolver.evictToken(id);
        long startMs = System.currentTimeMillis();
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            AuthResolver.ResolvedAuth auth = authResolver.resolve(system);
            IntegrationAuthType authType = IntegrationAuthType.parseOrDefault(system.getAuthType());
            if (authType == IntegrationAuthType.OAUTH2_CLIENT) {
                result.put("success", true);
                result.put("message", "OAuth2 客户端凭证校验通过，已成功获取访问令牌");
                result.put("durationMs", System.currentTimeMillis() - startMs);
                return result;
            }
            SafeOutboundHttpClient.OutboundRequest headReq = new SafeOutboundHttpClient.OutboundRequest(
                    system.getBaseUrl(),
                    "HEAD",
                    auth.headers(),
                    null,
                    8_000,
                    securityProperties.isStrictExternalOnly(),
                    64 * 1024
            );
            SafeOutboundHttpClient.OutboundResponse resp = safeHttpClient.execute(headReq);
            int status = resp.statusCode();
            result.put("success", true);
            result.put("statusCode", status);
            result.put("message", "目标地址连通正常（HTTP " + status + "）");
            result.put("durationMs", System.currentTimeMillis() - startMs);
            return result;
        } catch (BusinessException ex) {
            result.put("success", false);
            result.put("message", "连接测试失败：" + ex.getMessage());
            result.put("durationMs", System.currentTimeMillis() - startMs);
            return result;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            result.put("success", false);
            result.put("message", "连接测试已中止");
            result.put("durationMs", System.currentTimeMillis() - startMs);
            return result;
        } catch (Exception ex) {
            log.warn("外部系统连接测试失败: systemCode={}, reason={}", system.getSystemCode(), ex.getMessage());
            result.put("success", false);
            result.put("message", "连接测试失败：目标地址不可达或响应超时");
            result.put("durationMs", System.currentTimeMillis() - startMs);
            return result;
        }
    }

    @Override
    public PageResult<IntEndpointEntity> pageEndpoints(UserContext user, IntegrationEndpointQuery query) {
        String tenantId = normalizeTenant(user.tenantId());
        LambdaQueryWrapper<IntEndpointEntity> wrapper = new LambdaQueryWrapper<IntEndpointEntity>()
                .eq(IntEndpointEntity::getTenantId, tenantId)
                .orderByDesc(IntEndpointEntity::getUpdatedAt);
        if (query.systemId() != null) {
            wrapper.eq(IntEndpointEntity::getSystemId, query.systemId());
        }
        if (query.protocol() != null && !query.protocol().isBlank()) {
            wrapper.eq(IntEndpointEntity::getProtocol, query.protocol().trim().toUpperCase(Locale.ROOT));
        }
        if (query.keyword() != null && !query.keyword().isBlank()) {
            String kw = query.keyword().trim();
            wrapper.and(w -> w.like(IntEndpointEntity::getEndpointCode, kw)
                    .or()
                    .like(IntEndpointEntity::getEndpointName, kw)
                    .or()
                    .like(IntEndpointEntity::getPath, kw));
        }
        applyEndpointDataScope(user, wrapper);
        Page<IntEndpointEntity> page = endpointMapper.selectPage(
                new Page<>(query.safePageNum(), query.safePageSize()), wrapper);
        return PageResult.of(page.getRecords(), page.getTotal(), query.safePageNum(), query.safePageSize());
    }

    @Override
    public List<IntegrationEndpointSummary> listEnabledEndpoints(String tenantId) {
        String safeTenant = normalizeTenant(tenantId);
        List<IntSystemEntity> systems = systemMapper.selectList(
                new LambdaQueryWrapper<IntSystemEntity>()
                        .eq(IntSystemEntity::getTenantId, safeTenant)
                        .eq(IntSystemEntity::getStatus, IntegrationEnableStatus.ENABLED.name())
        );
        Map<UUID, IntSystemEntity> sysMap = new LinkedHashMap<>();
        for (IntSystemEntity sys : systems) {
            sysMap.put(sys.getId(), sys);
        }
        if (sysMap.isEmpty()) {
            return List.of();
        }
        List<IntEndpointEntity> endpoints = endpointMapper.selectList(
                new LambdaQueryWrapper<IntEndpointEntity>()
                        .eq(IntEndpointEntity::getTenantId, safeTenant)
                        .eq(IntEndpointEntity::getStatus, IntegrationEnableStatus.ENABLED.name())
                        .in(IntEndpointEntity::getSystemId, sysMap.keySet())
                        .orderByAsc(IntEndpointEntity::getEndpointCode)
        );
        List<IntegrationEndpointSummary> result = new ArrayList<>(endpoints.size());
        for (IntEndpointEntity ep : endpoints) {
            IntSystemEntity sys = sysMap.get(ep.getSystemId());
            if (sys != null) {
                List<String> paramNames = TemplateRenderUtil.extractParamNames(
                        ep.getPath(), ep.getQueryTemplate(), ep.getHeadersTemplate(), ep.getBodyTemplate());
                result.add(new IntegrationEndpointSummary(
                        ep.getId(), sys.getId(), sys.getSystemCode(), sys.getSystemName(),
                        ep.getEndpointCode(), ep.getEndpointName(), IntegrationProtocol.parseOrDefault(ep.getProtocol()),
                        ep.getHttpMethod(), ep.getPath(), ep.getDescription(), paramNames
                ));
            }
        }
        return result;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("创建外部接口定义")
    public IntEndpointEntity createEndpoint(UserContext user, IntegrationEndpointSaveRequest req) {
        validateEndpointRequest(req);
        String tenantId = normalizeTenant(user.tenantId());
        IntSystemEntity system = requireSystem(tenantId, req.systemId());
        DataScopeValidator.assertCanAccess(system.getOrgId(), system.getCreatedBy());

        String code = req.endpointCode().trim();
        Long exists = endpointMapper.selectCount(
                new LambdaQueryWrapper<IntEndpointEntity>()
                        .eq(IntEndpointEntity::getTenantId, tenantId)
                        .eq(IntEndpointEntity::getEndpointCode, code)
        );
        if (exists != null && exists > 0) {
            // 外部接口编码已存在：{0}
            throw BusinessException.of(IntegrationErrorCode.ENDPOINT_CODE_EXISTS, code);
        }

        OffsetDateTime now = OffsetDateTime.now();
        IntEndpointEntity entity = new IntEndpointEntity();
        entity.setId(UuidV7Util.nextId());
        entity.setTenantId(tenantId);
        entity.setOrgId(system.getOrgId() != null ? system.getOrgId() : DataScopeValidator.resolveWritableOrgId(null));
        applyEndpointFields(entity, req);
        entity.setDeleted(false);
        endpointMapper.insert(entity);
        return entity;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("更新外部接口定义")
    public IntEndpointEntity updateEndpoint(UserContext user, UUID id, IntegrationEndpointSaveRequest req) {
        validateEndpointRequest(req);
        String tenantId = normalizeTenant(user.tenantId());
        IntEndpointEntity existing = requireEndpoint(tenantId, id);
        DataScopeValidator.assertCanAccess(existing.getOrgId(), existing.getCreatedBy());
        IntSystemEntity targetSys = requireSystem(tenantId, req.systemId());
        DataScopeValidator.assertCanAccess(targetSys.getOrgId(), targetSys.getCreatedBy());

        String code = req.endpointCode().trim();
        Long dup = endpointMapper.selectCount(
                new LambdaQueryWrapper<IntEndpointEntity>()
                        .eq(IntEndpointEntity::getTenantId, tenantId)
                        .eq(IntEndpointEntity::getEndpointCode, code)
                        .ne(IntEndpointEntity::getId, id)
        );
        if (dup != null && dup > 0) {
            // 外部接口编码已被其他记录占用：{0}
            throw BusinessException.of(IntegrationErrorCode.ENDPOINT_CODE_OCCUPIED, code);
        }

        applyEndpointFields(existing, req);
        endpointMapper.updateById(existing);
        return existing;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("删除外部接口定义")
    public void deleteEndpoint(UserContext user, UUID id) {
        IntEndpointEntity existing = requireEndpoint(normalizeTenant(user.tenantId()), id);
        DataScopeValidator.assertCanAccess(existing.getOrgId(), existing.getCreatedBy());
        endpointMapper.deleteById(id);
    }

    @Override
    public IntegrationInvokeResponse debugEndpoint(UserContext user, UUID endpointId, EndpointDebugRequest req) {
        String tenantId = normalizeTenant(user.tenantId());
        IntEndpointEntity endpoint = requireEndpoint(tenantId, endpointId);
        DataScopeValidator.assertCanAccess(endpoint.getOrgId(), endpoint.getCreatedBy());
        IntSystemEntity system = requireSystem(tenantId, endpoint.getSystemId());
        DataScopeValidator.assertCanAccess(system.getOrgId(), system.getCreatedBy());
        IntegrationInvokeRequest invokeReq = new IntegrationInvokeRequest(
                tenantId,
                endpoint.getEndpointCode(),
                IntegrationCallerModule.DEBUG.name(),
                endpointId.toString(),
                req != null && req.params() != null ? req.params() : Map.of(),
                req != null && req.extraHeaders() != null ? req.extraHeaders() : Map.of()
        );
        return executeAndLog(system, endpoint, invokeReq, operatorName(user));
    }

    @Override
    public IntegrationInvokeResponse invoke(IntegrationInvokeRequest request, String operator) {
        if (request == null || request.endpointCode() == null || request.endpointCode().isBlank()) {
            // 外部接口编码不能为空
            throw BusinessException.of(IntegrationErrorCode.ENDPOINT_CODE_REQUIRED);
        }
        String tenantId = normalizeTenant(request.tenantId());
        IntEndpointEntity endpoint = endpointMapper.selectOne(
                new LambdaQueryWrapper<IntEndpointEntity>()
                        .eq(IntEndpointEntity::getTenantId, tenantId)
                        .eq(IntEndpointEntity::getEndpointCode, request.endpointCode().trim())
        );
        if (endpoint == null) {
            // 外部接口不存在：{0}
            throw BusinessException.of(IntegrationErrorCode.ENDPOINT_NOT_FOUND_BY_CODE, request.endpointCode());
        }
        if (!IntegrationEnableStatus.ENABLED.name().equalsIgnoreCase(endpoint.getStatus())) {
            // 外部接口已停用：{0}
            throw BusinessException.of(IntegrationErrorCode.ENDPOINT_DISABLED, endpoint.getEndpointCode());
        }
        IntSystemEntity system = requireSystem(tenantId, endpoint.getSystemId());
        if (!IntegrationEnableStatus.ENABLED.name().equalsIgnoreCase(system.getStatus())) {
            // 所属外部系统已停用：{0}
            throw BusinessException.of(IntegrationErrorCode.SYSTEM_DISABLED, system.getSystemCode());
        }
        return executeAndLog(system, endpoint, request, operator != null ? operator : "system");
    }

    @Override
    public PageResult<IntInvokeLogEntity> pageLogs(UserContext user, IntegrationLogQuery query) {
        String tenantId = normalizeTenant(user.tenantId());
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
        applyLogDataScope(user, wrapper);
        Page<IntInvokeLogEntity> page = logMapper.selectPage(
                new Page<>(query.safePageNum(), query.safePageSize()), wrapper);
        return PageResult.of(page.getRecords(), page.getTotal(), query.safePageNum(), query.safePageSize());
    }

    @Override
    public IntegrationInvokeResponse retryLog(UserContext user, UUID logId) {
        String tenantId = normalizeTenant(user.tenantId());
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
        Map<String, Object> params = readJsonMap(oldLog.getRequestParams());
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
        IntegrationInvokeRequest retryReq = new IntegrationInvokeRequest(
                tenantId,
                oldLog.getEndpointCode(),
                IntegrationCallerModule.RETRY.name(),
                oldLog.getCallerRefId(),
                params,
                Map.of()
        );
        return invoke(retryReq, operatorName(user));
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
    private IntegrationInvokeResponse executeAndLog(
            IntSystemEntity system,
            IntEndpointEntity endpoint,
            IntegrationInvokeRequest request,
            String operator
    ) {
        // Wave 1 G1 服务端唯一写入口收口：在发送任何真实外部请求前统一校验受控写凭据（覆盖调试/重放/内部调用）
        Map<String, String> outboundExtraHeaders = verifyAndSanitizeControlledWriteAction(system, endpoint, request);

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

        UUID logId = UuidV7Util.nextId();
        UserContext currentUser = UserContextHolder.get();
        UUID logOrgId = endpoint.getOrgId() != null ? endpoint.getOrgId()
                : (system.getOrgId() != null ? system.getOrgId()
                : (currentUser != null ? currentUser.activeOrgUuid() : null));

        // 落库前对 URL 敏感查询参数、请求头、请求体、响应体及提取结果统一执行脱敏与长度截断
        String maskedUrl = cryptoService.maskUrlQueryParams(execResult.requestUrl(), authQueryKeys);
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
        logEntity.setProtocol(protocol.name());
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
        if (operator != null && !operator.isBlank()) {
            logEntity.setCreatedBy(operator);
        }
        logMapper.insert(logEntity);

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
     * 将接口保存请求中的协议、模板与安全配置字段填充至接口实体。
     *
     * @param entity 待更新的接口实体
     * @param req    接口保存请求参数
     */
    private void applyEndpointFields(IntEndpointEntity entity, IntegrationEndpointSaveRequest req) {
        IntegrationProtocol protocol = IntegrationProtocol.parseOrDefault(req.protocol());
        entity.setSystemId(req.systemId());
        entity.setEndpointCode(req.endpointCode().trim());
        entity.setEndpointName(req.endpointName().trim());
        entity.setProtocol(protocol.name());
        entity.setHttpMethod(protocol == IntegrationProtocol.REST
                ? (req.httpMethod() != null && !req.httpMethod().isBlank() ? req.httpMethod().trim().toUpperCase(Locale.ROOT) : "POST")
                : "POST");
        entity.setPath(req.path() != null ? req.path().trim() : "");
        entity.setSoapAction(req.soapAction() != null ? req.soapAction().trim() : "");
        entity.setContentType(req.contentType() != null ? req.contentType().trim() : "");
        entity.setHeadersTemplate(req.headersTemplate() != null && !req.headersTemplate().isBlank() ? req.headersTemplate().trim() : "{}");
        entity.setQueryTemplate(req.queryTemplate() != null && !req.queryTemplate().isBlank() ? req.queryTemplate().trim() : "{}");
        entity.setBodyTemplate(req.bodyTemplate() != null ? req.bodyTemplate() : "");
        entity.setSuccessRule(req.successRule() != null && !req.successRule().isBlank() ? req.successRule().trim() : "{}");
        entity.setExtractRules(req.extractRules() != null && !req.extractRules().isBlank() ? req.extractRules().trim() : "{}");
        entity.setTimeoutMs(req.timeoutMs() != null && req.timeoutMs() > 0 ? clampTimeoutMs(req.timeoutMs(), 0) : 0);
        entity.setDescription(req.description() != null ? req.description().trim() : "");
        entity.setStatus(normalizeStatus(req.status()));
        // 未显式传值时：更新已有端点保留原保护标志，新建端点默认 false，防止普通编辑意外解除受控写保护
        if (req.controlledWriteAction() != null) {
            entity.setControlledWriteAction(req.controlledWriteAction());
        } else if (entity.getControlledWriteAction() == null) {
            entity.setControlledWriteAction(false);
        }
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
    private Map<String, String> verifyAndSanitizeControlledWriteAction(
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
        if (controlledCaller != controlledEndpoint || (!controlledEndpoint && !parsedHeaders.reservedHeaders().isEmpty())) {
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
        String canonicalJson = writeJsonSafe(ControlledActionTokenSigner.canonicalizeValue(safeParams));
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
                    .filter(trimmedKey::equalsIgnoreCase).findFirst().orElse(null);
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

    /**
     * 校验外部系统保存请求的必填字段与出站地址（含 OAuth2 tokenUrl）合法性。
     *
     * @param req 外部系统保存请求
     */
    private void validateSystemRequest(IntegrationSystemSaveRequest req) {
        if (req == null || req.systemCode() == null || req.systemCode().isBlank()) {
            // 外部系统编码不能为空
            throw BusinessException.of(IntegrationErrorCode.SYSTEM_CODE_REQUIRED);
        }
        if (req.systemName() == null || req.systemName().isBlank()) {
            // 外部系统名称不能为空
            throw BusinessException.of(IntegrationErrorCode.SYSTEM_NAME_REQUIRED);
        }
        validateOutboundUrl(req.baseUrl());
        if (req.authConfig() != null && req.authConfig().get("tokenUrl") != null) {
            String tokenUrl = String.valueOf(req.authConfig().get("tokenUrl")).trim();
            if (!tokenUrl.isBlank() && !SecretCryptoService.MASK_PLACEHOLDER.equals(tokenUrl)) {
                validateOutboundUrl(tokenUrl);
            }
        }
    }

    /**
     * 根据安全模式执行出站 URL SSRF 校验（严格公网模式或受控内网端点模式）。
     *
     * @param url 待校验的目标 URL
     */
    private void validateOutboundUrl(String url) {
        // 按配置区分严格公网校验（禁止私网/回环）与受控端点校验
        if (securityProperties.isStrictExternalOnly()) {
            UrlSafetyValidator.validateExternalUrl(url);
        } else {
            UrlSafetyValidator.validateControlledEndpointUrl(url);
        }
    }

    /**
     * 将超时毫秒数钳制在系统允许的安全区间内，空值或非正数时使用兜底值。
     *
     * @param rawTimeoutMs 原始超时毫秒数
     * @param fallback     默认值
     * @return 安全范围内的超时毫秒数
     */
    private int clampTimeoutMs(Integer rawTimeoutMs, int fallback) {
        if (rawTimeoutMs == null || rawTimeoutMs <= 0) {
            return fallback;
        }
        int clamped = SafeOutboundHttpClient.clampTimeout(rawTimeoutMs);
        return Math.min(clamped, securityProperties.getMaxTimeoutMs());
    }

    /**
     * 判断指定组织与创建人的记录是否在当前用户的数据范围权限内可见。
     *
     * @param user          当前用户上下文
     * @param recordOrgId   记录所属组织 ID
     * @param recordCreator 记录创建人标识
     * @return 是否有权访问
     */
    private boolean isVisibleToUser(UserContext user, UUID recordOrgId, String recordCreator) {
        if (user == null || !user.isAuthenticated()) {
            return false;
        }
        if (user.canAccessAllOrgs()) {
            return true;
        }
        boolean isCreator = user.matchesCreator(recordCreator);
        UUID activeOrg = user.activeOrgUuid();
        if (user.effectiveDataScope() == DataScopeType.SELF) {
            boolean sameOrg = recordOrgId == null || Objects.equals(recordOrgId, activeOrg);
            return isCreator && sameOrg;
        }
        Set<UUID> allowed = user.allowedOrgUuids();
        if (recordOrgId != null) {
            return allowed.contains(recordOrgId)
                    || (isCreator && activeOrg != null && Objects.equals(recordOrgId, activeOrg));
        }
        return isCreator;
    }

    /**
     * 为外部接口列表查询追加当前用户的数据范围过滤条件（支持 ALL / ORG / SELF 权限边界）。
     *
     * @param user    当前用户上下文
     * @param wrapper 接口查询条件包装器
     */
    private void applyEndpointDataScope(UserContext user, LambdaQueryWrapper<IntEndpointEntity> wrapper) {
        if (user == null || !user.isAuthenticated()) {
            wrapper.apply("1 = 0");
            return;
        }
        if (user.canAccessAllOrgs()) {
            return;
        }
        UUID activeOrg = user.activeOrgUuid();
        if (user.effectiveDataScope() == DataScopeType.SELF) {
            applyEndpointSelfFilter(user, wrapper, activeOrg);
            return;
        }
        Set<UUID> allowed = user.allowedOrgUuids();
        if (allowed.isEmpty()) {
            applyEndpointSelfFilter(user, wrapper, activeOrg);
            return;
        }
        wrapper.and(w -> {
            w.in(IntEndpointEntity::getOrgId, allowed)
                    .or(own -> {
                        own.and(c -> c.eq(IntEndpointEntity::getCreatedBy, operatorName(user))
                                .or().eq(IntEndpointEntity::getCreatedBy, user.userId()));
                        if (activeOrg != null) {
                            own.and(o -> o.isNull(IntEndpointEntity::getOrgId).or().eq(IntEndpointEntity::getOrgId, activeOrg));
                        } else {
                            own.isNull(IntEndpointEntity::getOrgId);
                        }
                    });
        });
    }

    /**
     * 为外部接口查询追加“仅本人创建且在当前激活组织内”的 SELF 数据范围条件。
     *
     * @param user      当前用户上下文
     * @param wrapper   接口查询条件包装器
     * @param activeOrg 当前激活组织 ID
     */
    private void applyEndpointSelfFilter(UserContext user, LambdaQueryWrapper<IntEndpointEntity> wrapper, UUID activeOrg) {
        wrapper.and(w -> w.eq(IntEndpointEntity::getCreatedBy, operatorName(user))
                .or().eq(IntEndpointEntity::getCreatedBy, user.userId()));
        if (activeOrg != null) {
            wrapper.and(w -> w.isNull(IntEndpointEntity::getOrgId).or().eq(IntEndpointEntity::getOrgId, activeOrg));
        }
    }

    /**
     * 为调用日志列表查询追加当前用户的数据范围过滤条件。
     *
     * @param user    当前用户上下文
     * @param wrapper 日志查询条件包装器
     */
    private void applyLogDataScope(UserContext user, LambdaQueryWrapper<IntInvokeLogEntity> wrapper) {
        if (user == null || !user.isAuthenticated()) {
            wrapper.apply("1 = 0");
            return;
        }
        if (user.canAccessAllOrgs()) {
            return;
        }
        UUID activeOrg = user.activeOrgUuid();
        if (user.effectiveDataScope() == DataScopeType.SELF) {
            applyLogSelfFilter(user, wrapper, activeOrg);
            return;
        }
        Set<UUID> allowed = user.allowedOrgUuids();
        if (allowed.isEmpty()) {
            applyLogSelfFilter(user, wrapper, activeOrg);
            return;
        }
        wrapper.and(w -> {
            w.in(IntInvokeLogEntity::getOrgId, allowed)
                    .or(own -> {
                        own.and(c -> c.eq(IntInvokeLogEntity::getCreatedBy, operatorName(user))
                                .or().eq(IntInvokeLogEntity::getCreatedBy, user.userId()));
                        if (activeOrg != null) {
                            own.and(o -> o.isNull(IntInvokeLogEntity::getOrgId).or().eq(IntInvokeLogEntity::getOrgId, activeOrg));
                        } else {
                            own.isNull(IntInvokeLogEntity::getOrgId);
                        }
                    });
        });
    }

    /**
     * 为调用日志查询追加“仅本人创建且在当前激活组织内”的 SELF 数据范围条件。
     *
     * @param user      当前用户上下文
     * @param wrapper   日志查询条件包装器
     * @param activeOrg 当前激活组织 ID
     */
    private void applyLogSelfFilter(UserContext user, LambdaQueryWrapper<IntInvokeLogEntity> wrapper, UUID activeOrg) {
        wrapper.and(w -> w.eq(IntInvokeLogEntity::getCreatedBy, operatorName(user))
                .or().eq(IntInvokeLogEntity::getCreatedBy, user.userId()));
        if (activeOrg != null) {
            wrapper.and(w -> w.isNull(IntInvokeLogEntity::getOrgId).or().eq(IntInvokeLogEntity::getOrgId, activeOrg));
        }
    }

    /**
     * 校验外部接口保存请求的所属系统、编码与名称必填项。
     *
     * @param req 外部接口保存请求
     */
    private void validateEndpointRequest(IntegrationEndpointSaveRequest req) {
        if (req == null || req.systemId() == null) {
            // 请选择所属外部系统
            throw BusinessException.of(IntegrationErrorCode.ENDPOINT_SYSTEM_REQUIRED);
        }
        if (req.endpointCode() == null || req.endpointCode().isBlank()) {
            // 接口编码不能为空
            throw BusinessException.of(IntegrationErrorCode.ENDPOINT_FIELD_CODE_REQUIRED);
        }
        if (req.endpointName() == null || req.endpointName().isBlank()) {
            // 接口名称不能为空
            throw BusinessException.of(IntegrationErrorCode.ENDPOINT_FIELD_NAME_REQUIRED);
        }
    }

    /**
     * 按租户与主键查询外部系统实体，不存在时抛出业务异常。
     *
     * @param tenantId 租户 ID
     * @param id       外部系统 ID
     * @return 外部系统实体
     */
    private IntSystemEntity requireSystem(String tenantId, UUID id) {
        IntSystemEntity entity = systemMapper.selectOne(
                new LambdaQueryWrapper<IntSystemEntity>()
                        .eq(IntSystemEntity::getTenantId, tenantId)
                        .eq(IntSystemEntity::getId, id)
        );
        if (entity == null) {
            // 外部系统连接器不存在
            throw BusinessException.of(IntegrationErrorCode.SYSTEM_NOT_FOUND);
        }
        return entity;
    }

    /**
     * 按租户与主键查询外部接口实体，不存在时抛出业务异常。
     *
     * @param tenantId 租户 ID
     * @param id       外部接口 ID
     * @return 外部接口实体
     */
    private IntEndpointEntity requireEndpoint(String tenantId, UUID id) {
        IntEndpointEntity entity = endpointMapper.selectOne(
                new LambdaQueryWrapper<IntEndpointEntity>()
                        .eq(IntEndpointEntity::getTenantId, tenantId)
                        .eq(IntEndpointEntity::getId, id)
        );
        if (entity == null) {
            // 外部接口定义不存在
            throw BusinessException.of(IntegrationErrorCode.ENDPOINT_NOT_FOUND);
        }
        return entity;
    }

    /**
     * 将外部系统实体转换为前端视图对象（解密后对敏感鉴权字段做掩码脱敏）。
     *
     * @param entity        外部系统实体
     * @param endpointCount 关联接口数量
     * @return 外部系统视图对象
     */
    private IntegrationSystemVO toSystemVO(IntSystemEntity entity, Long endpointCount) {
        Map<String, Object> maskedAuth = cryptoService.maskConfig(
                cryptoService.decryptConfig(entity.getAuthConfigEnc()));
        return new IntegrationSystemVO(
                entity.getId(),
                entity.getTenantId(),
                entity.getSystemCode(),
                entity.getSystemName(),
                entity.getBaseUrl(),
                entity.getDefaultProtocol(),
                entity.getAuthType(),
                maskedAuth,
                entity.getTimeoutMs(),
                entity.getDescription(),
                entity.getStatus(),
                endpointCount,
                entity.getCreatedBy(),
                entity.getCreatedAt(),
                entity.getUpdatedBy(),
                entity.getUpdatedAt()
        );
    }

    /**
     * 将 JSON 对象文本安全反序列化为键值 Map。
     *
     * @param json JSON 文本
     * @return 键值 Map
     */
    private Map<String, Object> readJsonMap(String json) {
        return JsonSupport.readMap(objectMapper, json);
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

    /**
     * 规范化启用/停用状态值（仅明确为 DISABLED 时返回停用，其余默认启用）。
     *
     * @param status 原始状态文本
     * @return 规范化后的状态枚举名
     */
    private String normalizeStatus(String status) {
        return IntegrationEnableStatus.DISABLED.name().equalsIgnoreCase(status)
                ? IntegrationEnableStatus.DISABLED.name()
                : IntegrationEnableStatus.ENABLED.name();
    }

    /**
     * 规范化租户标识，为空白时回退默认租户。
     *
     * @param tenantId 原始租户 ID
     * @return 规范化后的租户 ID
     */
    private String normalizeTenant(String tenantId) {
        return (tenantId == null || tenantId.isBlank()) ? TenantConstants.DEFAULT_TENANT : tenantId.trim();
    }

    /**
     * 提取用于审计与数据归属的操作人名称（优先用户名，其次用户 ID，无上下文时返回 system）。
     *
     * @param user 用户上下文
     * @return 操作人标识
     */
    private String operatorName(UserContext user) {
        if (user == null) {
            return "system";
        }
        return (user.username() != null && !user.username().isBlank()) ? user.username() : user.userId();
    }
}
