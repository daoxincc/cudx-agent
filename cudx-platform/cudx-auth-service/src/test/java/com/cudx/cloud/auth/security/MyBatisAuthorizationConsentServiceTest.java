package com.cudx.cloud.auth.security;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cudx.cloud.auth.entity.OAuth2AuthorizationConsentEntity;
import com.cudx.cloud.auth.mapper.OAuth2AuthorizationConsentMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsent;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link MyBatisAuthorizationConsentService} OAuth2 授权同意持久化单元测试。
 */
@ExtendWith(MockitoExtension.class)
class MyBatisAuthorizationConsentServiceTest {

    @Mock
    private OAuth2AuthorizationConsentMapper consentMapper;

    private MyBatisAuthorizationConsentService service;

    @BeforeEach
    void setUp() {
        service = new MyBatisAuthorizationConsentService(consentMapper);
    }

    @Test
    void save_insertsWhenNewAndUpdatesWhenExisting() {
        OAuth2AuthorizationConsent consent = OAuth2AuthorizationConsent.withId("client-1", "alice")
                .authority(new SimpleGrantedAuthority("SCOPE_openid"))
                .authority(new SimpleGrantedAuthority("SCOPE_profile"))
                .build();

        when(consentMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);
        service.save(consent);

        ArgumentCaptor<OAuth2AuthorizationConsentEntity> insertCaptor = ArgumentCaptor.forClass(OAuth2AuthorizationConsentEntity.class);
        verify(consentMapper).insert(insertCaptor.capture());
        assertEquals("client-1", insertCaptor.getValue().getRegisteredClientId());
        assertEquals("alice", insertCaptor.getValue().getPrincipalName());
        assertTrue(insertCaptor.getValue().getAuthorities().contains("SCOPE_openid"));

        OAuth2AuthorizationConsentEntity existing = new OAuth2AuthorizationConsentEntity();
        existing.setId(UUID.randomUUID());
        existing.setRegisteredClientId("client-1");
        existing.setPrincipalName("alice");
        when(consentMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(existing);

        service.save(consent);
        verify(consentMapper).updateById(existing);
    }

    @Test
    void findByIdAndRemove_workCorrectly() {
        when(consentMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);
        assertNull(service.findById("client-1", "alice"));

        OAuth2AuthorizationConsentEntity entity = new OAuth2AuthorizationConsentEntity();
        entity.setRegisteredClientId("client-1");
        entity.setPrincipalName("alice");
        entity.setAuthorities("SCOPE_openid, SCOPE_api");
        when(consentMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(entity);

        OAuth2AuthorizationConsent found = service.findById("client-1", "alice");
        assertNotNull(found);
        assertEquals(2, found.getAuthorities().size());

        service.remove(found);
        verify(consentMapper).delete(any(LambdaQueryWrapper.class));
    }
}
