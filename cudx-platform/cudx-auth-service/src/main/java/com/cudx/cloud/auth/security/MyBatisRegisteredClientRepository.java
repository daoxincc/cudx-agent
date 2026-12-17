package com.cudx.cloud.auth.security;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cudx.cloud.auth.entity.OAuth2RegisteredClientEntity;
import com.cudx.cloud.auth.mapper.OAuth2RegisteredClientMapper;
import com.cudx.cloud.common.util.UuidV7Util;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 基于 MyBatis-Plus（PostgreSQL {@code auth_center.oauth2_registered_client}）的 OAuth2 客户端仓库实现。
 */
@Slf4j
@Repository
public class MyBatisRegisteredClientRepository implements RegisteredClientRepository {

    private final OAuth2RegisteredClientMapper clientMapper;

    /**
     * 构造方法，注入客户端元数据 Mapper。
     *
     * @param clientMapper OAuth2 注册客户端 Mapper
     */
    public MyBatisRegisteredClientRepository(OAuth2RegisteredClientMapper clientMapper) {
        this.clientMapper = clientMapper;
    }

    /**
     * 新增或更新 OAuth2 注册客户端元数据。
     *
     * @param registeredClient 客户端定义对象
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void save(RegisteredClient registeredClient) {
        OAuth2RegisteredClientEntity existing = clientMapper.selectOne(
                new LambdaQueryWrapper<OAuth2RegisteredClientEntity>()
                        .eq(OAuth2RegisteredClientEntity::getClientId, registeredClient.getClientId())
        );
        OffsetDateTime now = OffsetDateTime.now();
        OAuth2RegisteredClientEntity entity = existing != null ? existing : new OAuth2RegisteredClientEntity();
        if (entity.getId() == null) {
            entity.setId(parseOrGenerateUuid(registeredClient.getId()));
            entity.setCreatedAt(now);
            entity.setEnabled(true);
        }
        entity.setClientId(registeredClient.getClientId());
        entity.setClientIdIssuedAt(registeredClient.getClientIdIssuedAt() != null
                ? registeredClient.getClientIdIssuedAt().atOffset(ZoneOffset.UTC) : now);
        entity.setClientSecret(registeredClient.getClientSecret());
        entity.setClientSecretExpiresAt(registeredClient.getClientSecretExpiresAt() != null
                ? registeredClient.getClientSecretExpiresAt().atOffset(ZoneOffset.UTC) : null);
        entity.setClientName(registeredClient.getClientName());
        entity.setClientAuthenticationMethods(registeredClient.getClientAuthenticationMethods().stream()
                .map(ClientAuthenticationMethod::getValue).collect(Collectors.joining(",")));
        entity.setAuthorizationGrantTypes(registeredClient.getAuthorizationGrantTypes().stream()
                .map(AuthorizationGrantType::getValue).collect(Collectors.joining(",")));
        entity.setRedirectUris(String.join(",", registeredClient.getRedirectUris()));
        entity.setPostLogoutRedirectUris(String.join(",", registeredClient.getPostLogoutRedirectUris()));
        entity.setScopes(String.join(",", registeredClient.getScopes()));
        entity.setAccessTokenTtlSeconds((int) registeredClient.getTokenSettings().getAccessTokenTimeToLive().toSeconds());
        entity.setRefreshTokenTtlSeconds((int) registeredClient.getTokenSettings().getRefreshTokenTimeToLive().toSeconds());
        entity.setRequireProofKey(registeredClient.getClientSettings().isRequireProofKey());
        entity.setRequireAuthorizationConsent(registeredClient.getClientSettings().isRequireAuthorizationConsent());
        entity.setUpdatedAt(now);
        if (existing == null) {
            clientMapper.insert(entity);
        } else {
            clientMapper.updateById(entity);
        }
    }

    /**
     * 按主键 ID 查询启用的 OAuth2 客户端。
     *
     * @param id 主键 UUID 字符串
     * @return 注册客户端对象，不存在或已禁用时返回 {@code null}
     */
    @Override
    public RegisteredClient findById(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        try {
            OAuth2RegisteredClientEntity entity = clientMapper.selectById(UUID.fromString(id.trim()));
            return entity != null && Boolean.TRUE.equals(entity.getEnabled()) ? toRegisteredClient(entity) : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /**
     * 按业务 {@code client_id} 查询启用的 OAuth2 客户端。
     *
     * @param clientId 客户端唯一标识
     * @return 注册客户端对象，不存在或已禁用时返回 {@code null}
     */
    @Override
    public RegisteredClient findByClientId(String clientId) {
        if (clientId == null || clientId.isBlank()) {
            return null;
        }
        OAuth2RegisteredClientEntity entity = clientMapper.selectOne(
                new LambdaQueryWrapper<OAuth2RegisteredClientEntity>()
                        .eq(OAuth2RegisteredClientEntity::getClientId, clientId.trim())
                        .eq(OAuth2RegisteredClientEntity::getEnabled, true)
        );
        return entity != null ? toRegisteredClient(entity) : null;
    }

    /**
     * 将数据库实体转换为 Spring Security {@link RegisteredClient}。
     *
     * @param entity 数据库客户端实体
     * @return Spring Security 注册客户端对象
     */
    private RegisteredClient toRegisteredClient(OAuth2RegisteredClientEntity entity) {
        RegisteredClient.Builder builder = RegisteredClient.withId(entity.getId().toString())
                .clientId(entity.getClientId())
                .clientName(entity.getClientName())
                .clientSecret(entity.getClientSecret());
        if (entity.getClientIdIssuedAt() != null) {
            builder.clientIdIssuedAt(entity.getClientIdIssuedAt().toInstant());
        }
        if (entity.getClientSecretExpiresAt() != null) {
            builder.clientSecretExpiresAt(entity.getClientSecretExpiresAt().toInstant());
        }
        for (String method : splitCsv(entity.getClientAuthenticationMethods())) {
            builder.clientAuthenticationMethod(resolveAuthMethod(method));
        }
        for (String grant : splitCsv(entity.getAuthorizationGrantTypes())) {
            builder.authorizationGrantType(resolveGrantType(grant));
        }
        for (String uri : splitCsv(entity.getRedirectUris())) {
            builder.redirectUri(uri);
        }
        for (String uri : splitCsv(entity.getPostLogoutRedirectUris())) {
            builder.postLogoutRedirectUri(uri);
        }
        for (String scope : splitCsv(entity.getScopes())) {
            builder.scope(scope);
        }
        int accessTtl = entity.getAccessTokenTtlSeconds() != null && entity.getAccessTokenTtlSeconds() > 0
                ? entity.getAccessTokenTtlSeconds() : 7200;
        int refreshTtl = entity.getRefreshTokenTtlSeconds() != null && entity.getRefreshTokenTtlSeconds() > 0
                ? entity.getRefreshTokenTtlSeconds() : 604800;

        builder.clientSettings(ClientSettings.builder()
                .requireProofKey(Boolean.TRUE.equals(entity.getRequireProofKey()))
                .requireAuthorizationConsent(Boolean.TRUE.equals(entity.getRequireAuthorizationConsent()))
                .build());
        builder.tokenSettings(TokenSettings.builder()
                .accessTokenTimeToLive(Duration.ofSeconds(accessTtl))
                .refreshTokenTimeToLive(Duration.ofSeconds(refreshTtl))
                .reuseRefreshTokens(false)
                .build());
        return builder.build();
    }

    /**
     * 解析客户端认证方式枚举。
     *
     * @param value 配置字符串
     * @return Spring Security 客户端认证方式
     */
    private ClientAuthenticationMethod resolveAuthMethod(String value) {
        if (ClientAuthenticationMethod.CLIENT_SECRET_BASIC.getValue().equals(value)) {
            return ClientAuthenticationMethod.CLIENT_SECRET_BASIC;
        }
        if (ClientAuthenticationMethod.CLIENT_SECRET_POST.getValue().equals(value)) {
            return ClientAuthenticationMethod.CLIENT_SECRET_POST;
        }
        if (ClientAuthenticationMethod.NONE.getValue().equals(value)) {
            return ClientAuthenticationMethod.NONE;
        }
        return new ClientAuthenticationMethod(value);
    }

    /**
     * 解析 OAuth2 授权模式枚举。
     *
     * @param value 配置字符串
     * @return Spring Security 授权模式对象
     */
    private AuthorizationGrantType resolveGrantType(String value) {
        if (AuthorizationGrantType.AUTHORIZATION_CODE.getValue().equals(value)) {
            return AuthorizationGrantType.AUTHORIZATION_CODE;
        }
        if (AuthorizationGrantType.REFRESH_TOKEN.getValue().equals(value)) {
            return AuthorizationGrantType.REFRESH_TOKEN;
        }
        if (AuthorizationGrantType.CLIENT_CREDENTIALS.getValue().equals(value)) {
            return AuthorizationGrantType.CLIENT_CREDENTIALS;
        }
        return new AuthorizationGrantType(value);
    }

    /**
     * 拆分逗号分隔配置项。
     *
     * @param csv 逗号分隔文本
     * @return 去空去重后的集合
     */
    private Set<String> splitCsv(String csv) {
        if (csv == null || csv.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(csv.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toSet());
    }

    /**
     * 解析 UUID 字符串，解析失败时生成新的 UUIDv7。
     *
     * @param raw 原始 ID 字符串
     * @return UUID 实例
     */
    private UUID parseOrGenerateUuid(String raw) {
        if (raw != null && !raw.isBlank()) {
            try {
                return UUID.fromString(raw.trim());
            } catch (IllegalArgumentException ex) {
                log.debug("Non-UUID OAuth2 client id '{}', fallback to UUIDv7: {}", raw, ex.getMessage());
            }
        }
        return UuidV7Util.nextId();
    }
}
