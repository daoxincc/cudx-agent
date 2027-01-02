package com.cudx.cloud.integration.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cudx.cloud.api.integration.enums.IntegrationAuthType;
import com.cudx.cloud.api.integration.enums.IntegrationProtocol;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeValidator;
import com.cudx.cloud.common.security.SafeOutboundHttpClient;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.integration.config.IntegrationSecurityProperties;
import com.cudx.cloud.integration.dto.IntegrationSystemSaveRequest;
import com.cudx.cloud.integration.dto.IntegrationSystemVO;
import com.cudx.cloud.integration.engine.AuthResolver;
import com.cudx.cloud.integration.engine.SecretCryptoService;
import com.cudx.cloud.integration.entity.IntEndpointEntity;
import com.cudx.cloud.integration.entity.IntSystemEntity;
import com.cudx.cloud.integration.enums.IntegrationErrorCode;
import com.cudx.cloud.integration.mapper.IntEndpointMapper;
import com.cudx.cloud.integration.mapper.IntSystemMapper;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 外部系统连接器管理协作者。
 * <p>
 * 负责外部系统连接器的列表查询、创建、更新、删除、连通性测试及凭据脱敏视图组装。
 */
@Slf4j
final class IntegrationSystemManager {

    private final IntSystemMapper systemMapper;
    private final IntEndpointMapper endpointMapper;
    private final SecretCryptoService cryptoService;
    private final AuthResolver authResolver;
    private final IntegrationSecurityProperties securityProperties;
    private final SafeOutboundHttpClient safeHttpClient;

    /**
     * 外部系统管理协作者依赖集合。
     *
     * @param systemMapper       外部系统数据访问接口
     * @param endpointMapper     外部接口数据访问接口
     * @param cryptoService      敏感配置加解密服务
     * @param authResolver       鉴权解析器
     * @param securityProperties 集成安全配置属性
     * @param safeHttpClient     安全出站 HTTP 客户端
     */
    record Dependencies(
            IntSystemMapper systemMapper,
            IntEndpointMapper endpointMapper,
            SecretCryptoService cryptoService,
            AuthResolver authResolver,
            IntegrationSecurityProperties securityProperties,
            SafeOutboundHttpClient safeHttpClient
    ) {
    }

    /**
     * 构造方法，注入外部系统管理所需依赖。
     *
     * @param deps 外部系统管理协作者依赖集合
     */
    IntegrationSystemManager(Dependencies deps) {
        this.systemMapper = deps.systemMapper();
        this.endpointMapper = deps.endpointMapper();
        this.cryptoService = deps.cryptoService();
        this.authResolver = deps.authResolver();
        this.securityProperties = deps.securityProperties();
        this.safeHttpClient = deps.safeHttpClient();
    }

    /**
     * 查询当前用户可见的外部系统连接器列表，并附带各系统下的接口数量统计。
     *
     * @param user    当前用户上下文
     * @param keyword 模糊检索关键字
     * @return 外部系统视图对象列表
     */
    List<IntegrationSystemVO> listSystems(UserContext user, String keyword) {
        String tenantId = IntegrationDataScopeSupport.normalizeTenant(user.tenantId());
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
                .filter(sys -> IntegrationDataScopeSupport.isVisibleToUser(user, sys.getOrgId(), sys.getCreatedBy()))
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

    /**
     * 创建外部系统连接器并加密保存鉴权配置。
     *
     * @param user 当前用户上下文
     * @param req  外部系统保存请求
     * @return 新建的外部系统视图对象
     */
    IntegrationSystemVO createSystem(UserContext user, IntegrationSystemSaveRequest req) {
        validateSystemRequest(req);
        String tenantId = IntegrationDataScopeSupport.normalizeTenant(user.tenantId());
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
        entity.setTimeoutMs(IntegrationDataScopeSupport.clampTimeoutMs(securityProperties, req.timeoutMs(), 15_000));
        entity.setDescription(req.description() != null ? req.description().trim() : "");
        entity.setStatus(IntegrationDataScopeSupport.normalizeStatus(req.status()));
        entity.setDeleted(false);
        systemMapper.insert(entity);
        return toSystemVO(entity, 0L);
    }

    /**
     * 更新外部系统连接器配置并在变更后驱逐其 OAuth2 令牌缓存。
     *
     * @param user 当前用户上下文
     * @param id   外部系统主键 ID
     * @param req  外部系统保存请求
     * @return 更新后的外部系统视图对象
     */
    IntegrationSystemVO updateSystem(UserContext user, UUID id, IntegrationSystemSaveRequest req) {
        validateSystemRequest(req);
        String tenantId = IntegrationDataScopeSupport.normalizeTenant(user.tenantId());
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
        existing.setTimeoutMs(IntegrationDataScopeSupport.clampTimeoutMs(securityProperties, req.timeoutMs(), 15_000));
        existing.setDescription(req.description() != null ? req.description().trim() : "");
        existing.setStatus(IntegrationDataScopeSupport.normalizeStatus(req.status()));
        systemMapper.updateById(existing);
        authResolver.evictToken(id);

        Long epCount = endpointMapper.selectCount(
                new LambdaQueryWrapper<IntEndpointEntity>()
                        .eq(IntEndpointEntity::getTenantId, tenantId)
                        .eq(IntEndpointEntity::getSystemId, id)
        );
        return toSystemVO(existing, epCount != null ? epCount : 0L);
    }

    /**
     * 删除外部系统连接器（存在关联接口定义时拒绝删除）。
     *
     * @param user 当前用户上下文
     * @param id   外部系统主键 ID
     */
    void deleteSystem(UserContext user, UUID id) {
        String tenantId = IntegrationDataScopeSupport.normalizeTenant(user.tenantId());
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

    /**
     * 测试外部系统连接器的鉴权与网络连通性。
     *
     * @param user 当前用户上下文
     * @param id   外部系统主键 ID
     * @return 连接测试结果（包含 success、statusCode、message、durationMs）
     */
    Map<String, Object> testSystemConnection(UserContext user, UUID id) {
        IntSystemEntity system = requireSystem(IntegrationDataScopeSupport.normalizeTenant(user.tenantId()), id);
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

    /**
     * 按租户与主键查询外部系统实体，不存在时抛出业务异常。
     *
     * @param tenantId 租户 ID
     * @param id       外部系统 ID
     * @return 外部系统实体
     */
    IntSystemEntity requireSystem(String tenantId, UUID id) {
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
        IntegrationDataScopeSupport.validateOutboundUrl(securityProperties, req.baseUrl());
        if (req.authConfig() != null && req.authConfig().get("tokenUrl") != null) {
            String tokenUrl = String.valueOf(req.authConfig().get("tokenUrl")).trim();
            if (!tokenUrl.isBlank() && !SecretCryptoService.MASK_PLACEHOLDER.equals(tokenUrl)) {
                IntegrationDataScopeSupport.validateOutboundUrl(securityProperties, tokenUrl);
            }
        }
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
}
