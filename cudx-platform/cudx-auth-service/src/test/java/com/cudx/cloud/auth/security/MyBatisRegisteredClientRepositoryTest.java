package com.cudx.cloud.auth.security;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cudx.cloud.auth.entity.OAuth2RegisteredClientEntity;
import com.cudx.cloud.auth.mapper.OAuth2RegisteredClientMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link MyBatisRegisteredClientRepository} 客户端持久化与领域模型转换单元测试。
 */
@ExtendWith(MockitoExtension.class)
class MyBatisRegisteredClientRepositoryTest {

    @Mock
    private OAuth2RegisteredClientMapper clientMapper;

    private MyBatisRegisteredClientRepository repository;

    @BeforeEach
    void setUp() {
        repository = new MyBatisRegisteredClientRepository(clientMapper);
    }

    @Test
    void save_insertsNewClientAndUpdatesExistingClient() {
        RegisteredClient client = RegisteredClient.withId("non-uuid-id")
                .clientId("cudx-web")
                .clientIdIssuedAt(Instant.now())
                .clientSecret("{bcrypt}sec")
                .clientSecretExpiresAt(Instant.now().plusSeconds(3600))
                .clientName("CUDX Web")
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                .redirectUri("https://app.cudx.local/callback")
                .postLogoutRedirectUri("https://app.cudx.local/")
                .scope("openid")
                .scope("api")
                .clientSettings(ClientSettings.builder().requireProofKey(true).requireAuthorizationConsent(true).build())
                .tokenSettings(TokenSettings.builder()
                        .accessTokenTimeToLive(Duration.ofSeconds(3600))
                        .refreshTokenTimeToLive(Duration.ofSeconds(86400))
                        .build())
                .build();

        when(clientMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);
        repository.save(client);

        ArgumentCaptor<OAuth2RegisteredClientEntity> captor = ArgumentCaptor.forClass(OAuth2RegisteredClientEntity.class);
        verify(clientMapper).insert(captor.capture());
        assertNotNull(captor.getValue().getId());
        assertEquals("cudx-web", captor.getValue().getClientId());
        assertTrue(captor.getValue().getRequireProofKey());

        // 更新已有记录
        OAuth2RegisteredClientEntity existing = captor.getValue();
        when(clientMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(existing);
        repository.save(client);
        verify(clientMapper).updateById(existing);
    }

    @Test
    void findByIdAndFindByClientId_mapEntityAndHandleInvalidOrDisabled() {
        assertNull(repository.findById(" "));
        assertNull(repository.findById("not-a-uuid"));
        assertNull(repository.findByClientId(" "));

        UUID id = UUID.randomUUID();
        OAuth2RegisteredClientEntity disabled = new OAuth2RegisteredClientEntity();
        disabled.setId(id);
        disabled.setEnabled(false);
        when(clientMapper.selectById(id)).thenReturn(disabled);
        assertNull(repository.findById(id.toString()));

        OAuth2RegisteredClientEntity enabled = new OAuth2RegisteredClientEntity();
        enabled.setId(id);
        enabled.setClientId("cudx-svc");
        enabled.setClientName("CUDX Service");
        enabled.setClientSecret("secret");
        enabled.setClientIdIssuedAt(OffsetDateTime.now());
        enabled.setClientSecretExpiresAt(OffsetDateTime.now().plusDays(1));
        enabled.setClientAuthenticationMethods("client_secret_basic,client_secret_post,none,custom_method");
        enabled.setAuthorizationGrantTypes("authorization_code,refresh_token,client_credentials,urn:ietf:params:oauth:grant-type:password");
        enabled.setRedirectUris("https://a.local/cb");
        enabled.setPostLogoutRedirectUris("https://a.local/logout");
        enabled.setScopes("openid,profile");
        enabled.setAccessTokenTtlSeconds(1800);
        enabled.setRefreshTokenTtlSeconds(7200);
        enabled.setRequireProofKey(true);
        enabled.setRequireAuthorizationConsent(false);
        enabled.setEnabled(true);

        when(clientMapper.selectById(id)).thenReturn(enabled);
        RegisteredClient byId = repository.findById(id.toString());
        assertNotNull(byId);
        assertEquals("cudx-svc", byId.getClientId());
        assertEquals(Duration.ofSeconds(1800), byId.getTokenSettings().getAccessTokenTimeToLive());
        assertTrue(byId.getClientSettings().isRequireProofKey());

        when(clientMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(enabled);
        RegisteredClient byClientId = repository.findByClientId(" cudx-svc ");
        assertNotNull(byClientId);
        assertEquals(id.toString(), byClientId.getId());
    }
}
