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

    private static final String STATUS_ENABLED = "ENABLED";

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
        entity.setAuthConfigEnc(cryptoService.encryptConfig(req.authConfig()));
        entity.setTimeoutMs(clampTimeoutMs(req.timeoutMs(), 15_000));
        entity.setDescription(req.description() != null ? req.description().trim() : "");
        entity.setStatus(normalizeStatus(req.status()));
        entity.setCreatedBy(operatorName(user));
        entity.setCreatedAt(now);
        entity.setUpdatedBy(operatorName(user));
        entity.setUpdatedAt(now);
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
        Map<String, Object> mergedPlain = cryptoService.mergeSecretFields(oldPlain, req.authConfig());

        existing.setSystemCode(code);
        existing.setSystemName(req.systemName().trim());
        existing.setBaseUrl(req.baseUrl().trim());
        existing.setDefaultProtocol(IntegrationProtocol.parseOrDefault(req.defaultProtocol()).name());
        existing.setAuthType(IntegrationAuthType.parseOrDefault(req.authType()).name());
        existing.setAuthConfigEnc(cryptoService.encryptConfig(mergedPlain));
        existing.setTimeoutMs(clampTimeoutMs(req.timeoutMs(), 15_000));
        existing.setDescription(req.description() != null ? req.description().trim() : "");
        existing.setStatus(normalizeStatus(req.status()));
        existing.setUpdatedBy(operatorName(user));
        existing.setUpdatedAt(OffsetDateTime.now());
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
            log.warn("Test system connection failed for {}: {}", system.getSystemCode(), ex.getMessage());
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
                        .eq(IntSystemEntity::getStatus, STATUS_ENABLED)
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
                        .eq(IntEndpointEntity::getStatus, STATUS_ENABLED)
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
        entity.setCreatedBy(operatorName(user));
        entity.setCreatedAt(now);
        entity.setUpdatedBy(operatorName(user));
        entity.setUpdatedAt(now);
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
        existing.setUpdatedBy(operatorName(user));
        existing.setUpdatedAt(OffsetDateTime.now());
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
        if (!STATUS_ENABLED.equalsIgnoreCase(endpoint.getStatus())) {
            // 外部接口已停用：{0}
            throw BusinessException.of(IntegrationErrorCode.ENDPOINT_DISABLED, endpoint.getEndpointCode());
        }
        IntSystemEntity system = requireSystem(tenantId, endpoint.getSystemId());
        if (!STATUS_ENABLED.equalsIgnoreCase(system.getStatus())) {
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
            log.warn("Integration invoke failed before protocol call for {}: {}", endpoint.getEndpointCode(), ex.getMessage());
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
        logEntity.setCreatedBy(operator);
        logEntity.setCreatedAt(OffsetDateTime.now());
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
     * 校验受控写端点的执行凭据（覆盖调试、日志重放、内部调用等全部写路径），
     * 并在校验通过后剔除内部签名请求头，防止泄露给外部系统。
     */
    private Map<String, String> verifyAndSanitizeControlledWriteAction(
            IntSystemEntity system,
            IntEndpointEntity endpoint,
            IntegrationInvokeRequest request
    ) {
        Map<String, String> rawHeaders = request.extraHeaders() != null ? request.extraHeaders() : Map.of();
        if (!Boolean.TRUE.equals(endpoint.getControlledWriteAction())) {
            return rawHeaders;
        }
        String callerModule = request.callerModule() != null
                ? request.callerModule().trim().toUpperCase(Locale.ROOT)
                : "";
        if (!IntegrationCallerModule.CONTROLLED_ACTION.name().equals(callerModule)) {
            // 受控写端点禁止通过调试、重放或普通内部通道直接调用，必须走受控审批动作执行入口
            throw BusinessException.of(IntegrationErrorCode.CONTROLLED_WRITE_DIRECT_FORBIDDEN);
        }
        String secret = securityProperties.resolveControlledActionSecret();
        if (secret.isBlank()) {
            // 受控写端点验签密钥未配置，已默认拒绝执行
            throw BusinessException.of(IntegrationErrorCode.CONTROLLED_WRITE_SECRET_MISSING);
        }
        String actionId = findHeaderIgnoreCase(rawHeaders, ControlledActionTokenSigner.HEADER_ACTION_ID);
        String token = findHeaderIgnoreCase(rawHeaders, ControlledActionTokenSigner.HEADER_ACTION_TOKEN);
        String headerParamsHash = findHeaderIgnoreCase(rawHeaders, ControlledActionTokenSigner.HEADER_PARAMS_HASH);
        String expiresAtRaw = findHeaderIgnoreCase(rawHeaders, ControlledActionTokenSigner.HEADER_EXPIRES_AT);
        if (actionId == null || token == null || headerParamsHash == null || expiresAtRaw == null) {
            // 缺少受控写动作执行凭据头，拒绝执行外部写入
            throw BusinessException.of(IntegrationErrorCode.CONTROLLED_WRITE_HEADERS_MISSING);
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
        Map<String, String> sanitized = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : rawHeaders.entrySet()) {
            String key = entry.getKey();
            if (key == null) {
                continue;
            }
            if (key.equalsIgnoreCase(ControlledActionTokenSigner.HEADER_ACTION_ID)
                    || key.equalsIgnoreCase(ControlledActionTokenSigner.HEADER_ACTION_TOKEN)
                    || key.equalsIgnoreCase(ControlledActionTokenSigner.HEADER_PARAMS_HASH)
                    || key.equalsIgnoreCase(ControlledActionTokenSigner.HEADER_EXPIRES_AT)) {
                continue;
            }
            sanitized.put(key, entry.getValue());
        }
        return sanitized;
    }

    private String findHeaderIgnoreCase(Map<String, String> headers, String targetKey) {
        if (headers == null || headers.isEmpty()) {
            return null;
        }
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(targetKey)
                    && entry.getValue() != null && !entry.getValue().isBlank()) {
                return entry.getValue().trim();
            }
        }
        return null;
    }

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

    private void validateOutboundUrl(String url) {
        if (securityProperties.isStrictExternalOnly()) {
            UrlSafetyValidator.validateExternalUrl(url);
        } else {
            UrlSafetyValidator.validateControlledEndpointUrl(url);
        }
    }

    private int clampTimeoutMs(Integer rawTimeoutMs, int fallback) {
        if (rawTimeoutMs == null || rawTimeoutMs <= 0) {
            return fallback;
        }
        int clamped = SafeOutboundHttpClient.clampTimeout(rawTimeoutMs);
        return Math.min(clamped, securityProperties.getMaxTimeoutMs());
    }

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

    private void applyEndpointSelfFilter(UserContext user, LambdaQueryWrapper<IntEndpointEntity> wrapper, UUID activeOrg) {
        wrapper.and(w -> w.eq(IntEndpointEntity::getCreatedBy, operatorName(user))
                .or().eq(IntEndpointEntity::getCreatedBy, user.userId()));
        if (activeOrg != null) {
            wrapper.and(w -> w.isNull(IntEndpointEntity::getOrgId).or().eq(IntEndpointEntity::getOrgId, activeOrg));
        }
    }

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

    private void applyLogSelfFilter(UserContext user, LambdaQueryWrapper<IntInvokeLogEntity> wrapper, UUID activeOrg) {
        wrapper.and(w -> w.eq(IntInvokeLogEntity::getCreatedBy, operatorName(user))
                .or().eq(IntInvokeLogEntity::getCreatedBy, user.userId()));
        if (activeOrg != null) {
            wrapper.and(w -> w.isNull(IntInvokeLogEntity::getOrgId).or().eq(IntInvokeLogEntity::getOrgId, activeOrg));
        }
    }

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

    private Map<String, Object> readJsonMap(String json) {
        return JsonSupport.readMap(objectMapper, json);
    }

    private String writeJsonSafe(Object value) {
        return JsonSupport.toJson(objectMapper, value);
    }

    private String sanitizeJsonOrTruncate(String raw, int maxLen) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.startsWith("{") && trimmed.length() <= maxLen * 2) {
            try {
                Map<String, Object> parsed = objectMapper.readValue(
                        trimmed, new TypeReference<LinkedHashMap<String, Object>>() {});
                return truncate(writeJsonSafe(AuditSanitizer.sanitizeMap(parsed)), maxLen);
            } catch (Exception ex) {
                log.debug("Payload is not a standard JSON object for sanitization: {}", ex.getMessage());
            }
        }
        return truncate(raw, maxLen);
    }

    private String truncate(String s, int maxLen) {
        if (s == null) {
            return "";
        }
        return s.length() <= maxLen ? s : s.substring(0, maxLen) + "...(truncated)";
    }

    private String normalizeStatus(String status) {
        return "DISABLED".equalsIgnoreCase(status) ? "DISABLED" : STATUS_ENABLED;
    }

    private String normalizeTenant(String tenantId) {
        return (tenantId == null || tenantId.isBlank()) ? TenantConstants.DEFAULT_TENANT : tenantId.trim();
    }

    private String operatorName(UserContext user) {
        if (user == null) {
            return "system";
        }
        return (user.username() != null && !user.username().isBlank()) ? user.username() : user.userId();
    }
}
