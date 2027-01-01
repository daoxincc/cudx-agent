package com.cudx.cloud.auth.security;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * {@link PasswordGrantAuthenticationConverter} 密码模式参数解析单元测试。
 */
class PasswordGrantAuthenticationConverterTest {

    private final PasswordGrantAuthenticationConverter converter = new PasswordGrantAuthenticationConverter();

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void convert_returnsNullForOtherGrantTypes() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setParameter(OAuth2ParameterNames.GRANT_TYPE, "client_credentials");
        assertNull(converter.convert(request));
    }

    @Test
    void convert_throwsWhenUsernameOrPasswordMissing() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setParameter(OAuth2ParameterNames.GRANT_TYPE, PasswordGrantAuthenticationToken.PASSWORD_GRANT_TYPE.getValue());
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("cudx-web", "secret"));
        for (String missing : new String[]{"username", "password"}) {
            request.setParameter("username", "alice");
            request.setParameter("password", "Secret@123");
            request.removeParameter(missing);
            assertEquals(OAuth2ErrorCodes.INVALID_REQUEST,
                    assertThrows(OAuth2AuthenticationException.class, () -> converter.convert(request)).getError().getErrorCode());
            request.setParameter(missing, "   ");
            assertEquals(OAuth2ErrorCodes.INVALID_REQUEST,
                    assertThrows(OAuth2AuthenticationException.class, () -> converter.convert(request)).getError().getErrorCode());
        }
    }

    @Test
    void convert_buildsPasswordGrantTokenWithTrimmedUsernameAndScopes() {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("cudx-web", "secret"));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setParameter(OAuth2ParameterNames.GRANT_TYPE, PasswordGrantAuthenticationToken.PASSWORD_GRANT_TYPE.getValue());
        request.setParameter("username", " alice ");
        request.setParameter("password", " Secret@123 ");
        request.setParameter(OAuth2ParameterNames.SCOPE, " openid  profile api openid ");

        Authentication auth = converter.convert(request);

        PasswordGrantAuthenticationToken token = assertInstanceOf(PasswordGrantAuthenticationToken.class, auth);
        assertEquals("alice", token.getUsername());
        assertEquals(" Secret@123 ", token.getPassword());
        assertEquals(Set.of("openid", "profile", "api"), token.getScopes());
    }
}
