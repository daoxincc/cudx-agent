package com.cudx.cloud.auth.controller;

import com.cudx.cloud.auth.dto.OAuth2LoginResponse;
import com.cudx.cloud.auth.dto.OAuth2TokenResponse;
import com.cudx.cloud.auth.service.AuthFacadeService;
import com.cudx.cloud.auth.service.AuthSessionPolicyService;
import com.cudx.cloud.auth.service.AuthSessionPolicyService.SessionPolicySnapshot;
import com.cudx.cloud.auth.service.AuthSessionPolicyService.UpdateSessionPolicyCommand;
import com.cudx.cloud.common.audit.AuditRequestContextHolder;
import com.cudx.cloud.common.logging.CudxTraceIdConverter;
import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.web.CommonGlobalExceptionHandler;
import com.cudx.cloud.common.web.SecurityPermissionInterceptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 在服务内验证控制器参数绑定、响应和真实权限拦截器，不经过网关。 */
@SpringBootTest(classes = {AuthFacadeController.class, AuthSessionPolicyController.class},
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"spring.cloud.nacos.config.enabled=false", "spring.cloud.nacos.discovery.enabled=false"})
class AuthControllerContractTest {

    private static final String POLICY = "/auth/sessions/policy";
    private static final String USER = AuthHeaderConstants.HEADER_USER_ID;
    private static final String PERMISSIONS = AuthHeaderConstants.HEADER_USER_PERMISSIONS;

    @MockitoBean
    private AuthFacadeService facade;
    @MockitoBean
    private AuthSessionPolicyService policies;
    @Autowired
    private AuthFacadeController facadeController;
    @Autowired
    private AuthSessionPolicyController policyController;

    private MockMvc mvc;

    /** 复用公共权限拦截器和业务异常映射。 */
    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(facadeController, policyController)
                .addInterceptors(new SecurityPermissionInterceptor())
                .setControllerAdvice(new CommonGlobalExceptionHandler()).build();
    }

    /** 未登录请求应被拒绝，且不进入策略服务。 */
    @Test
    void anonymousRead() throws Exception {
        mvc.perform(get(POLICY)).andExpect(status().isUnauthorized());
        verifyNoInteractions(policies);
        assertContextCleared();
    }

    /** 只读账号不能修改策略，拒绝后不得遗留用户、审计和链路上下文。 */
    @Test
    void deniedWrite() throws Exception {
        mvc.perform(put(POLICY).header(USER, "reader").header(PERMISSIONS, "menu:audit:login-logs")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(policies);
        assertContextCleared();
    }

    /** 检查当前请求线程是否已经清理。 */
    private void assertContextCleared() {
        assertNull(UserContextHolder.get());
        assertNull(AuditRequestContextHolder.get());
        assertNull(MDC.get(CudxTraceIdConverter.MDC_TRACE_ID_KEY));
    }

    /** 分别验证读取权限、编辑权限和缺省刷新时长的绑定。 */
    @Test
    void readAndEdit() throws Exception {
        when(policies.getPolicy()).thenReturn(new SessionPolicySnapshot("web", 300, 3600));
        mvc.perform(get(POLICY).header(USER, "reader").header(PERMISSIONS, "menu:audit:login-logs"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.accessTokenTtlSeconds").value(300));
        when(policies.updatePolicy(new UpdateSessionPolicyCommand(600L, null)))
                .thenReturn(new SessionPolicySnapshot("web", 600, 43200));
        mvc.perform(put(POLICY).header(USER, "editor").header(PERMISSIONS, "sys:user:edit")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"accessTokenTtlSeconds\":600}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.refreshTokenTtlSeconds").value(43200));
        assertContextCleared();
    }

    /** 登录及续签保留令牌字段与用户资料。 */
    @Test
    void loginAndRefresh() throws Exception {
        when(facade.login("alice", "sample", "cap-token-1")).thenReturn(
                new OAuth2LoginResponse("access", "first", "Bearer", 600, Map.of("name", "alice")));
        mvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"password\":\"sample\",\"captchaToken\":\"cap-token-1\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.user.name").value("alice"))
                .andExpect(jsonPath("$.data.refreshToken").value("first"));
        when(facade.refresh("first")).thenReturn(new OAuth2TokenResponse("next", "second", "Bearer", 600));
        mvc.perform(post("/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"first\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.accessToken").value("next"));
    }

    /** 切换组织时传递当前身份与旧令牌，退出时刷新令牌可选。 */
    @Test
    void switchAndLogout() throws Exception {
        UUID org = UUID.randomUUID();
        mvc.perform(post("/auth/switch-org").header(USER, "alice").header("Authorization", "Bearer old")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"targetOrgId\":\"" + org + "\",\"refreshToken\":\"first\"}"))
                .andExpect(status().isOk());
        verify(facade).switchOrg(new AuthFacadeService.SwitchOrgCommand("alice", org, "Bearer old", "first"));
        mvc.perform(post("/auth/logout").header("Authorization", "Bearer old")).andExpect(status().isOk());
        verify(facade).logout("Bearer old", null);
        mvc.perform(post("/auth/logout").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"first\"}")).andExpect(status().isOk());
        verify(facade).logout(null, "first");
    }

    /** 强制下线需要编辑权限，结果保留目标用户和实际撤销数量。 */
    @Test
    void kickOut() throws Exception {
        mvc.perform(delete("/auth/sessions/bob").header(USER, "reader")).andExpect(status().isForbidden());
        verifyNoInteractions(facade);
        assertContextCleared();
        when(facade.kickOutUser("bob")).thenReturn(3L);
        mvc.perform(delete("/auth/sessions/bob").header(USER, "editor").header(PERMISSIONS, "sys:user:edit"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.userId").value("bob"))
                .andExpect(jsonPath("$.data.revokedSessions").value(3));
    }
}
