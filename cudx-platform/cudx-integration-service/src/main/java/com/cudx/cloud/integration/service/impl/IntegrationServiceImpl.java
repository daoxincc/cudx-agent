package com.cudx.cloud.integration.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import com.cudx.cloud.api.integration.dto.IntegrationEndpointSummary;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest;
import com.cudx.cloud.api.integration.dto.IntegrationInvokeResponse;
import com.cudx.cloud.api.integration.enums.IntegrationCallerModule;
import com.cudx.cloud.api.integration.enums.IntegrationProtocol;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.SafeOutboundHttpClient;
import com.cudx.cloud.common.security.UserContext;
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
import com.cudx.cloud.integration.engine.SecretCryptoService;
import com.cudx.cloud.integration.engine.TemplateRenderUtil;
import com.cudx.cloud.integration.entity.IntEndpointEntity;
import com.cudx.cloud.integration.entity.IntInvokeLogEntity;
import com.cudx.cloud.integration.entity.IntSystemEntity;
import com.cudx.cloud.integration.enums.IntegrationEnableStatus;
import com.cudx.cloud.integration.enums.IntegrationErrorCode;
import com.cudx.cloud.integration.mapper.IntEndpointMapper;
import com.cudx.cloud.integration.mapper.IntInvokeLogMapper;
import com.cudx.cloud.integration.mapper.IntSystemMapper;
import com.cudx.cloud.integration.service.IntegrationService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 外部接口管理与多协议集成中心核心实现。
 * <p>
 * 负责对外暴露统一事务与审计边界以及外部接口定义管理，将外部系统连接器管理委托给
 * {@link IntegrationSystemManager}，将协议执行、受控写验签与脱敏日志落库委托给
 * {@link IntegrationInvocationExecutor} 与 {@link ControlledWriteActionVerifier}。
 */
@Service
public class IntegrationServiceImpl implements IntegrationService {

    private final IntSystemMapper systemMapper;
    private final IntEndpointMapper endpointMapper;
    private final IntegrationSecurityProperties securityProperties;
    private final IntegrationSystemManager systemManager;
    private final IntegrationInvocationExecutor invocationExecutor;

    /**
     * 构造方法，注入数据访问层、协议适配引擎与安全组件并初始化内部协作者。
     *
     * @param systemMapper       外部系统数据访问接口
     * @param endpointMapper     外部接口数据访问接口
     * @param logMapper          调用日志数据访问接口
     * @param cryptoService      敏感配置加解密服务
     * @param authResolver       外部鉴权解析器
     * @param protocolAdapters   多协议适配器列表
     * @param securityProperties 集成安全配置属性
     * @param guardService       熔断与限流守卫服务
     * @param objectMapper       Jackson 对象映射器
     */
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
        this.securityProperties = securityProperties;
        SafeOutboundHttpClient safeHttpClient = new SafeOutboundHttpClient();
        this.systemManager = new IntegrationSystemManager(new IntegrationSystemManager.Dependencies(
                systemMapper, endpointMapper, cryptoService, authResolver, securityProperties, safeHttpClient));
        ControlledWriteActionVerifier controlledWriteVerifier =
                new ControlledWriteActionVerifier(securityProperties, objectMapper);
        this.invocationExecutor = new IntegrationInvocationExecutor(new IntegrationInvocationExecutor.Dependencies(
                logMapper, cryptoService, authResolver, protocolAdapters,
                securityProperties, guardService, controlledWriteVerifier, objectMapper));
    }

    @Override
    public List<IntegrationSystemVO> listSystems(UserContext user, String keyword) {
        return systemManager.listSystems(user, keyword);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("创建外部系统连接器")
    public IntegrationSystemVO createSystem(UserContext user, IntegrationSystemSaveRequest req) {
        return systemManager.createSystem(user, req);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("更新外部系统连接器")
    public IntegrationSystemVO updateSystem(UserContext user, UUID id, IntegrationSystemSaveRequest req) {
        return systemManager.updateSystem(user, id, req);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("删除外部系统连接器")
    public void deleteSystem(UserContext user, UUID id) {
        systemManager.deleteSystem(user, id);
    }

    @Override
    public Map<String, Object> testSystemConnection(UserContext user, UUID id) {
        return systemManager.testSystemConnection(user, id);
    }

    @Override
    public PageResult<IntEndpointEntity> pageEndpoints(UserContext user, IntegrationEndpointQuery query) {
        String tenantId = IntegrationDataScopeSupport.normalizeTenant(user.tenantId());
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
        IntegrationDataScopeSupport.applyDataScope(
                user, wrapper, IntEndpointEntity::getOrgId, IntEndpointEntity::getCreatedBy);
        Page<IntEndpointEntity> page = endpointMapper.selectPage(
                new Page<>(query.safePageNum(), query.safePageSize()), wrapper);
        return PageResult.of(page.getRecords(), page.getTotal(), query.safePageNum(), query.safePageSize());
    }

    @Override
    public List<IntegrationEndpointSummary> listEnabledEndpoints(String tenantId) {
        String safeTenant = IntegrationDataScopeSupport.normalizeTenant(tenantId);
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
        String tenantId = IntegrationDataScopeSupport.normalizeTenant(user.tenantId());
        IntSystemEntity system = systemManager.requireSystem(tenantId, req.systemId());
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
        String tenantId = IntegrationDataScopeSupport.normalizeTenant(user.tenantId());
        IntEndpointEntity existing = requireEndpoint(tenantId, id);
        DataScopeValidator.assertCanAccess(existing.getOrgId(), existing.getCreatedBy());
        IntSystemEntity targetSys = systemManager.requireSystem(tenantId, req.systemId());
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
        IntEndpointEntity existing = requireEndpoint(IntegrationDataScopeSupport.normalizeTenant(user.tenantId()), id);
        DataScopeValidator.assertCanAccess(existing.getOrgId(), existing.getCreatedBy());
        endpointMapper.deleteById(id);
    }

    @Override
    public IntegrationInvokeResponse debugEndpoint(UserContext user, UUID endpointId, EndpointDebugRequest req) {
        String tenantId = IntegrationDataScopeSupport.normalizeTenant(user.tenantId());
        IntEndpointEntity endpoint = requireEndpoint(tenantId, endpointId);
        DataScopeValidator.assertCanAccess(endpoint.getOrgId(), endpoint.getCreatedBy());
        IntSystemEntity system = systemManager.requireSystem(tenantId, endpoint.getSystemId());
        DataScopeValidator.assertCanAccess(system.getOrgId(), system.getCreatedBy());
        IntegrationInvokeRequest invokeReq = new IntegrationInvokeRequest(
                tenantId,
                endpoint.getEndpointCode(),
                IntegrationCallerModule.DEBUG.name(),
                endpointId.toString(),
                req != null && req.params() != null ? req.params() : Map.of(),
                req != null && req.extraHeaders() != null ? req.extraHeaders() : Map.of()
        );
        return invocationExecutor.executeAndLog(
                system, endpoint, invokeReq, IntegrationDataScopeSupport.operatorName(user));
    }

    @Override
    public IntegrationInvokeResponse invoke(IntegrationInvokeRequest request, String operator) {
        if (request == null || request.endpointCode() == null || request.endpointCode().isBlank()) {
            // 外部接口编码不能为空
            throw BusinessException.of(IntegrationErrorCode.ENDPOINT_CODE_REQUIRED);
        }
        String tenantId = IntegrationDataScopeSupport.normalizeTenant(request.tenantId());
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
        IntSystemEntity system = systemManager.requireSystem(tenantId, endpoint.getSystemId());
        if (!IntegrationEnableStatus.ENABLED.name().equalsIgnoreCase(system.getStatus())) {
            // 所属外部系统已停用：{0}
            throw BusinessException.of(IntegrationErrorCode.SYSTEM_DISABLED, system.getSystemCode());
        }
        return invocationExecutor.executeAndLog(system, endpoint, request, operator != null ? operator : "system");
    }

    @Override
    public PageResult<IntInvokeLogEntity> pageLogs(UserContext user, IntegrationLogQuery query) {
        return invocationExecutor.pageLogs(user, query);
    }

    @Override
    public IntegrationInvokeResponse retryLog(UserContext user, UUID logId) {
        IntegrationInvokeRequest retryReq = invocationExecutor.buildRetryRequest(user, logId);
        return invoke(retryReq, IntegrationDataScopeSupport.operatorName(user));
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
                ? (req.httpMethod() != null && !req.httpMethod().isBlank()
                ? req.httpMethod().trim().toUpperCase(Locale.ROOT)
                : "POST")
                : "POST");
        entity.setPath(req.path() != null ? req.path().trim() : "");
        entity.setSoapAction(req.soapAction() != null ? req.soapAction().trim() : "");
        entity.setContentType(req.contentType() != null ? req.contentType().trim() : "");
        entity.setHeadersTemplate(req.headersTemplate() != null && !req.headersTemplate().isBlank()
                ? req.headersTemplate().trim() : "{}");
        entity.setQueryTemplate(req.queryTemplate() != null && !req.queryTemplate().isBlank()
                ? req.queryTemplate().trim() : "{}");
        entity.setBodyTemplate(req.bodyTemplate() != null ? req.bodyTemplate() : "");
        entity.setSuccessRule(req.successRule() != null && !req.successRule().isBlank()
                ? req.successRule().trim() : "{}");
        entity.setExtractRules(req.extractRules() != null && !req.extractRules().isBlank()
                ? req.extractRules().trim() : "{}");
        entity.setTimeoutMs(req.timeoutMs() != null && req.timeoutMs() > 0
                ? IntegrationDataScopeSupport.clampTimeoutMs(securityProperties, req.timeoutMs(), 0)
                : 0);
        entity.setDescription(req.description() != null ? req.description().trim() : "");
        entity.setStatus(IntegrationDataScopeSupport.normalizeStatus(req.status()));
        // 未显式传值时：更新已有端点保留原保护标志，新建端点默认 false，防止普通编辑意外解除受控写保护
        if (req.controlledWriteAction() != null) {
            entity.setControlledWriteAction(req.controlledWriteAction());
        } else if (entity.getControlledWriteAction() == null) {
            entity.setControlledWriteAction(false);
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
}
