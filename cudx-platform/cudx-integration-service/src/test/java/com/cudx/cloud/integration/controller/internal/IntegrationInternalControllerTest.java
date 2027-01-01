package com.cudx.cloud.integration.controller.internal;

import com.cudx.cloud.api.integration.dto.IntegrationInvokeRequest;
import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.common.web.CommonGlobalExceptionHandler;
import com.cudx.cloud.common.web.SecurityPermissionInterceptor;
import com.cudx.cloud.integration.enums.IntegrationErrorCode;
import com.cudx.cloud.integration.service.IntegrationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Map;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 内部调用和端点发现必须使用一致的租户上下文。 */
@ExtendWith(MockitoExtension.class)
class IntegrationInternalControllerTest {

    private static final String ENDPOINTS = "/integration/internal/endpoints";
    private static final String INVOKE = "/integration/internal/invoke";

    @Mock
    private IntegrationService service;
    private MockMvc mvc;

    /** 模拟带有当前用户身份的内部请求。 */
    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new IntegrationInternalController(service))
                .defaultRequest(get("/").header(AuthHeaderConstants.HEADER_USER_ID, "alice")
                        .header(AuthHeaderConstants.HEADER_TENANT_ID, "tenant-a"))
                .addInterceptors(new SecurityPermissionInterceptor())
                .setControllerAdvice(new CommonGlobalExceptionHandler()).build();
    }

    /**
     * 端点发现未指定租户时继承用户租户。
     *
     * @throws Exception 请求执行失败
     */
    @Test
    void discoveryInheritsTenant() throws Exception {
        mvc.perform(get(ENDPOINTS)).andExpect(status().isOk());
        verify(service).listEnabledEndpoints("tenant-a");
    }

    /**
     * 空白租户继承用户租户，并保留业务参数、调用方和附加头。
     *
     * @throws Exception 请求执行失败
     */
    @Test
    void invokeInheritsTenantWithoutDroppingArguments() throws Exception {
        mvc.perform(post(INVOKE).contentType(MediaType.APPLICATION_JSON).content("""
                {"tenantId":"  ","endpointCode":"orders","callerModule":"WORKFLOW","callerRefId":"wf1",
                 "params":{"id":7},"extraHeaders":{"Accept":"application/json"}}
                """)).andExpect(status().isOk());
        verify(service).invoke(new IntegrationInvokeRequest("tenant-a", "orders", "WORKFLOW", "wf1",
                Map.of("id", 7), Map.of("Accept", "application/json")), "alice");
    }

    /**
     * 发现和调用均拒绝与当前用户不一致的租户。
     *
     * @throws Exception 请求执行失败
     */
    @Test
    void differentTenantNeverReachesService() throws Exception {
        String code = IntegrationErrorCode.INTERNAL_TENANT_MISMATCH.messageCode();
        mvc.perform(get(ENDPOINTS).param("tenantId", "tenant-b"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.messageCode").value(code));
        mvc.perform(post(INVOKE).contentType(MediaType.APPLICATION_JSON).content("""
                {"tenantId":"tenant-b","endpointCode":"orders"}
                """)).andExpect(status().isForbidden()).andExpect(jsonPath("$.messageCode").value(code));
        verifyNoInteractions(service);
    }

    /**
     * 无用户上下文的服务调用可以明确指定租户。
     *
     * @throws Exception 请求执行失败
     */
    @Test
    void backgroundServiceKeepsExplicitTenant() throws Exception {
        var client = MockMvcBuilders.standaloneSetup(new IntegrationInternalController(service)).build();
        client.perform(get(ENDPOINTS).param("tenantId", "tenant-b")).andExpect(status().isOk());
        verify(service).listEnabledEndpoints("tenant-b");
        client.perform(post(INVOKE).contentType(MediaType.APPLICATION_JSON).content("""
                {"tenantId":"tenant-b","endpointCode":"orders"}
                """)).andExpect(status().isOk());
        verify(service).invoke(new IntegrationInvokeRequest("tenant-b", "orders", null, null, null, null),
                "internal-service");
    }
}
