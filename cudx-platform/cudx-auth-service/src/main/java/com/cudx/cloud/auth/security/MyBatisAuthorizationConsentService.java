package com.cudx.cloud.auth.security;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cudx.cloud.auth.entity.OAuth2AuthorizationConsentEntity;
import com.cudx.cloud.auth.mapper.OAuth2AuthorizationConsentMapper;
import com.cudx.cloud.common.util.UuidV7Util;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsent;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsentService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.stream.Collectors;

/**
 * 基于 MyBatis-Plus（PostgreSQL {@code auth_center.oauth2_authorization_consent}）的 OAuth2 授权同意服务。
 */
@Service
public class MyBatisAuthorizationConsentService implements OAuth2AuthorizationConsentService {

    private final OAuth2AuthorizationConsentMapper consentMapper;

    /**
     * 构造方法，注入授权同意记录 Mapper。
     *
     * @param consentMapper 授权同意记录 Mapper
     */
    public MyBatisAuthorizationConsentService(OAuth2AuthorizationConsentMapper consentMapper) {
        this.consentMapper = consentMapper;
    }

    /**
     * 保存或更新用户对客户端的授权同意记录。
     *
     * @param authorizationConsent 授权同意对象
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void save(OAuth2AuthorizationConsent authorizationConsent) {
        OAuth2AuthorizationConsentEntity existing = findEntity(
                authorizationConsent.getRegisteredClientId(), authorizationConsent.getPrincipalName());
        String authoritiesCsv = authorizationConsent.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .collect(Collectors.joining(","));
        if (existing == null) {
            OAuth2AuthorizationConsentEntity entity = new OAuth2AuthorizationConsentEntity();
            entity.setId(UuidV7Util.nextId());
            entity.setRegisteredClientId(authorizationConsent.getRegisteredClientId());
            entity.setPrincipalName(authorizationConsent.getPrincipalName());
            entity.setAuthorities(authoritiesCsv);
            entity.setCreatedAt(OffsetDateTime.now());
            consentMapper.insert(entity);
        } else {
            existing.setAuthorities(authoritiesCsv);
            consentMapper.updateById(existing);
        }
    }

    /**
     * 移除指定用户对客户端的授权同意记录。
     *
     * @param authorizationConsent 授权同意对象
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void remove(OAuth2AuthorizationConsent authorizationConsent) {
        consentMapper.delete(new LambdaQueryWrapper<OAuth2AuthorizationConsentEntity>()
                .eq(OAuth2AuthorizationConsentEntity::getRegisteredClientId, authorizationConsent.getRegisteredClientId())
                .eq(OAuth2AuthorizationConsentEntity::getPrincipalName, authorizationConsent.getPrincipalName()));
    }

    /**
     * 查询指定客户端与主体的授权同意记录。
     *
     * @param registeredClientId 注册客户端 ID
     * @param principalName      用户主体名称
     * @return 授权同意对象，不存在返回 {@code null}
     */
    @Override
    public OAuth2AuthorizationConsent findById(String registeredClientId, String principalName) {
        OAuth2AuthorizationConsentEntity entity = findEntity(registeredClientId, principalName);
        if (entity == null) {
            return null;
        }
        OAuth2AuthorizationConsent.Builder builder = OAuth2AuthorizationConsent
                .withId(entity.getRegisteredClientId(), entity.getPrincipalName());
        if (entity.getAuthorities() != null && !entity.getAuthorities().isBlank()) {
            Arrays.stream(entity.getAuthorities().split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .map(SimpleGrantedAuthority::new)
                    .forEach(builder::authority);
        }
        return builder.build();
    }

    /**
     * 按客户端 ID 与主体名查询数据库实体。
     *
     * @param registeredClientId 注册客户端 ID
     * @param principalName      用户主体名
     * @return 数据库实体或 {@code null}
     */
    private OAuth2AuthorizationConsentEntity findEntity(String registeredClientId, String principalName) {
        return consentMapper.selectOne(new LambdaQueryWrapper<OAuth2AuthorizationConsentEntity>()
                .eq(OAuth2AuthorizationConsentEntity::getRegisteredClientId, registeredClientId)
                .eq(OAuth2AuthorizationConsentEntity::getPrincipalName, principalName));
    }
}
