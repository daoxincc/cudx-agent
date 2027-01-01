package com.cudx.cloud.auth.config;

import com.cudx.cloud.auth.security.CudxPasswordEncoder;
import com.cudx.cloud.auth.security.CudxUserDetails;
import com.cudx.cloud.auth.security.CudxUserDetailsService;
import com.cudx.cloud.auth.security.PasswordGrantAuthenticationToken;
import com.cudx.cloud.auth.security.RsaKeyManager;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.common.security.AuthScopeCacheConstants;
import com.cudx.cloud.common.security.BuiltInRoleConstants;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.security.oauth2.server.authorization.autoconfigure.servlet.OAuth2AuthorizationServerJwtAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.InMemoryRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 通过实际授权服务器及默认过滤链验证端点路由、授权范围和签发结果。 */
@SpringBootTest(classes = AuthorizationServerChainTest.Fixture.class,
        properties = {"spring.cloud.nacos.config.enabled=false", "spring.cloud.nacos.discovery.enabled=false",
                "cudx.oauth2.issuer=http://127.0.0.1:8090"})
class AuthorizationServerChainTest {

    private static final String ISSUER = "http://127.0.0.1:8090";
    private static final String CLIENT = "test-client";
    private static final String SECRET = "test-secret";

    /** 仅替换外部依赖及持久层，使用生产链及令牌生成器。 */
    @Configuration
    @ImportAutoConfiguration(OAuth2AuthorizationServerJwtAutoConfiguration.class)
    @EnableWebMvc
    @EnableWebSecurity
    @Import({AuthorizationServerConfig.class, RsaKeyManager.class, CudxPasswordEncoder.class})
    static class Fixture {
        /**
         * 创建只允许读取和列举的测试客户端。
         *
         * @return 客户端仓库
         */
        @Bean
        RegisteredClientRepository clients() {
            var client = RegisteredClient.withId(CLIENT).clientId(CLIENT).clientSecret("{noop}" + SECRET)
                    .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                    .authorizationGrantType(PasswordGrantAuthenticationToken.PASSWORD_GRANT_TYPE)
                    .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                    .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                    .scope("read").scope("list").build();
            return new InMemoryRegisteredClientRepository(client);
        }

        /**
         * 提供可回查签发结果的授权存储。
         *
         * @return 内存授权服务
         */
        @Bean
        OAuth2AuthorizationService authorizations() {
            return new InMemoryOAuth2AuthorizationService();
        }
    }

    @Autowired
    private WebApplicationContext context;
    @Autowired
    @Qualifier("springSecurityFilterChain")
    private Filter security;
    @Autowired
    private OAuth2AuthorizationService authorizations;
    @Autowired
    private JwtDecoder decoder;
    @MockitoBean
    private CudxUserDetailsService users;
    @MockitoBean
    private StringRedisTemplate cache;
    @MockitoBean
    private ValueOperations<String, String> values;
    private MockMvc mvc;

    /** 通过容器注册的过滤链处理请求。 */
    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(security).build();
    }

    /**
     * 构造经过客户端认证的授权请求。
     *
     * @return 表单请求
     */
    private MockHttpServletRequestBuilder grant() {
        return clientRequest(PasswordGrantAuthenticationToken.PASSWORD_GRANT_TYPE)
                .param("username", "alice").param("password", "test-password");
    }

    /**
     * 创建指定授权方式的客户端请求。
     *
     * @param type 授权方式
     * @return 带客户端认证头的表单请求
     */
    private MockHttpServletRequestBuilder clientRequest(AuthorizationGrantType type) {
        return post("/oauth2/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .header(HttpHeaders.AUTHORIZATION, "Basic " + HttpHeaders.encodeBasicAuth(CLIENT, SECRET, null))
                .param("grant_type", type.getValue());
    }

    /** 发现文档必须公布配置的颁发方及本服务端点。 */
    @Test
    void discoveryUsesConfiguredIssuer() throws Exception {
        mvc.perform(get("/.well-known/openid-configuration"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.issuer").value(ISSUER))
                .andExpect(jsonPath("$.token_endpoint").value(ISSUER + "/oauth2/token"))
                .andExpect(jsonPath("$.jwks_uri").value(ISSUER + "/oauth2/jwks"));
    }

    /** 公钥端点仅返回验签材料。 */
    @Test
    void exposesOnlyPublicKey() throws Exception {
        mvc.perform(get("/oauth2/jwks")).andExpect(status().isOk())
                .andExpect(jsonPath("$.keys[0].kid").isNotEmpty())
                .andExpect(jsonPath("$.keys[0].n").isNotEmpty())
                .andExpect(jsonPath("$.keys[0].d").doesNotExist());
    }

    /** 浏览器表单提交缺少防伪令牌时，在认证前拒绝。 */
    @Test
    void formLoginRetainsCsrfProtection() throws Exception {
        mvc.perform(post("/login").param("username", "alice").param("password", "test-password"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(users);
    }

    /** 混合范围必须由密码授权提供方拒绝。 */
    @Test
    void invalidScopeReturnsProtocolError() throws Exception {
        mvc.perform(grant().param("scope", "read other")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth2ErrorCodes.INVALID_SCOPE))
                .andExpect(jsonPath("$.access_token").doesNotExist())
                .andExpect(jsonPath("$.refresh_token").doesNotExist());
        verifyNoInteractions(users);
    }

    /** 实际签发后核对持久化授权、访问范围和租户身份。 */
    @Test
    void validSubsetIssuesAndStoresMatchingTokens() throws Exception {
        stubUser(List.of("org-a"), "{noop}test-password");
        var response = mvc.perform(grant().param("scope", "read")).andExpect(status().isOk())
                .andExpect(jsonPath("$.scope").value("read"))
                .andExpect(jsonPath("$.refresh_token").isNotEmpty())
                .andReturn().getResponse();
        var body = new ObjectMapper().readTree(response.getContentAsByteArray());
        String access = body.get("access_token").asString();
        var saved = authorizations.findByToken(access, OAuth2TokenType.ACCESS_TOKEN);
        assertNotNull(saved);
        assertEquals(Set.of("read"), saved.getAuthorizedScopes());
        assertEquals("alice", saved.getPrincipalName());
        assertEquals(body.get("refresh_token").asString(), saved.getRefreshToken().getToken().getTokenValue());
        var claims = decoder.decode(access);
        assertEquals(ISSUER, claims.getIssuer().toString());
        assertEquals("u-1", claims.getSubject());
        assertEquals("tenant-a", claims.getClaimAsString("tenantId"));
        assertEquals("org-a", claims.getClaimAsString("orgId"));
        assertEquals("org-a", claims.getClaimAsString("allowedOrgIds"));
        assertEquals(false, claims.getClaimAsBoolean("admin"));
        assertNotNull(claims.getId());
    }

    /** 客户端凭证授权只继承请求范围，不得绑定用户身份或刷新令牌。 */
    @Test
    void serviceClientReceivesOnlyRequestedPermissions() throws Exception {
        var result = mvc.perform(clientRequest(AuthorizationGrantType.CLIENT_CREDENTIALS).param("scope", "list"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.refresh_token").doesNotExist()).andReturn();
        var claims = decode(result.getResponse().getContentAsByteArray());
        assertEquals(CLIENT, claims.getSubject());
        assertEquals(TenantConstants.DEFAULT_TENANT, claims.getClaimAsString("tenantId"));
        assertEquals(BuiltInRoleConstants.ROLE_SERVICE_CLIENT, claims.getClaimAsString("roles"));
        assertEquals("list", claims.getClaimAsString("perms"));
        assertEquals(false, claims.getClaimAsBoolean("admin"));
        verifyNoInteractions(users);
    }

    /** 缺少密码时转换器必须直接返回协议错误。 */
    @Test
    void missingPasswordStopsBeforeUserLookup() throws Exception {
        mvc.perform(clientRequest(PasswordGrantAuthenticationToken.PASSWORD_GRANT_TYPE).param("username", "alice"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth2ErrorCodes.INVALID_REQUEST))
                .andExpect(jsonPath("$.access_token").doesNotExist());
        verifyNoInteractions(users);
    }

    /** 用户凭据不匹配时禁止返回任何令牌。 */
    @Test
    void wrongPasswordReturnsInvalidGrant() throws Exception {
        stubUser(List.of("org-a"), "{noop}different-password");
        mvc.perform(grant()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth2ErrorCodes.INVALID_GRANT))
                .andExpect(jsonPath("$.access_token").doesNotExist())
                .andExpect(jsonPath("$.refresh_token").doesNotExist());
        verify(users).loadUserByUsername("alice");
    }

    /** 等于组织上限时使用内联集合，超出一项时只携带租户范围内的缓存引用。 */
    @Test
    void organizationLimitSwitchesFromInlineToReference() throws Exception {
        int limit = AuthHeaderConstants.MAX_INLINE_ALLOWED_ORG_IDS;
        var orgs = IntStream.rangeClosed(0, limit).mapToObj(i -> "org-" + i).toList();
        when(cache.opsForValue()).thenReturn(values);
        stubUser(orgs.subList(0, limit), "{noop}test-password");
        var first = mvc.perform(grant()).andExpect(status().isOk()).andReturn();
        var inline = decode(first.getResponse().getContentAsByteArray());
        assertEquals(String.join(",", orgs.subList(0, limit)), inline.getClaimAsString("allowedOrgIds"));
        assertEquals("", inline.getClaimAsString("allowedOrgRef"));
        assertEquals(Set.of("read", "list"), Set.copyOf(inline.getClaimAsStringList("scope")));
        verifyNoInteractions(values);

        stubUser(orgs, "{noop}test-password");
        var second = mvc.perform(grant()).andExpect(status().isOk()).andReturn();
        var referenced = decode(second.getResponse().getContentAsByteArray());
        String ref = AuthScopeCacheConstants.computeOrgSetRef(orgs);
        assertEquals("", referenced.getClaimAsString("allowedOrgIds"));
        assertEquals(ref, referenced.getClaimAsString("allowedOrgRef"));
        verify(values).set(AuthScopeCacheConstants.orgSetKey("tenant-a", ref),
                String.join(",", orgs.stream().sorted().toList()), AuthScopeCacheConstants.ORG_SET_TTL);
    }

    /**
     * 设置当前测试的用户资料。
     *
     * @param orgs 允许访问的组织
     * @param password 已编码的测试密码
     */
    private void stubUser(List<String> orgs, String password) {
        var user = new CudxUserDetails(new CudxUserDetails.InitSpec(
                "u-1", "tenant-a", "alice", "测试用户", password,
                true, false, orgs.getFirst(), "ORG_A", "部门", "CUSTOM",
                orgs, List.of("USER"), List.of("sys:user:list")));
        when(users.loadUserByUsername("alice")).thenReturn(user);
    }

    /**
     * 验签并读取响应中的访问令牌。
     *
     * @param response 令牌端点的响应体
     * @return 已验签的令牌
     */
    private Jwt decode(byte[] response) {
        return decoder.decode(new ObjectMapper().readTree(response).get("access_token").asString());
    }
}
