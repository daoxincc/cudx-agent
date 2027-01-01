package com.cudx.cloud.integration.controller;

import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.common.web.CommonGlobalExceptionHandler;
import com.cudx.cloud.common.web.SecurityPermissionInterceptor;
import com.cudx.cloud.integration.dto.IntegrationEndpointQuery;
import com.cudx.cloud.integration.service.IntegrationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 验证外部接口定义控制器的权限、租户传递及参数绑定。 */
@SpringBootTest(classes = IntegrationEndpointController.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"spring.cloud.nacos.config.enabled=false", "spring.cloud.nacos.discovery.enabled=false"})
class IntegrationEndpointControllerTest {

    private static final String PATH = "/integration/endpoints";
    private static final String PERMISSIONS = AuthHeaderConstants.HEADER_USER_PERMISSIONS;
    private static final String MANAGE = "integration:endpoint:manage";
    private static final String DEBUG = "integration:endpoint:debug";

    @Autowired
    private IntegrationEndpointController controller;
    @MockitoBean
    private IntegrationService service;
    private MockMvc mvc;

    /** 使用服务内的租户、用户身份和公共权限拦截器。 */
    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(controller)
                .defaultRequest(get("/").header(AuthHeaderConstants.HEADER_USER_ID, "alice")
                        .header(AuthHeaderConstants.HEADER_TENANT_ID, "tenant-a"))
                .addInterceptors(new SecurityPermissionInterceptor())
                .setControllerAdvice(new CommonGlobalExceptionHandler()).build();
    }

    /** 工作流设计者可查询当前租户启用接口，但不能直接删除。 */
    @Test
    void listScopedToTenant() throws Exception {
        String designer = "menu:workflow:definitions";
        mvc.perform(get(PATH + "/enabled").header(PERMISSIONS, designer)).andExpect(status().isOk());
        verify(service).listEnabledEndpoints("tenant-a");
        mvc.perform(delete(PATH + "/{id}", UUID.randomUUID()).header(PERMISSIONS, designer))
                .andExpect(status().isForbidden());
    }

    /** 查询保留筛选条件和默认分页。 */
    @Test
    void pageDefaults() throws Exception {
        mvc.perform(get(PATH).header(PERMISSIONS, "menu:system:integration").param("keyword", "order"))
                .andExpect(status().isOk());
        verify(service).pageEndpoints(argThat(user -> "tenant-a".equals(user.tenantId())),
                eq(new IntegrationEndpointQuery(null, "order", null, 1, 20)));
    }

    /** 调试与管理权限独立，拒绝的请求不调用业务层。 */
    @Test
    void managementAndDebugAreSeparate() throws Exception {
        UUID id = UUID.randomUUID();
        mvc.perform(post(PATH + "/{id}/debug", id).header(PERMISSIONS, MANAGE)).andExpect(status().isForbidden());
        mvc.perform(delete(PATH + "/{id}", id).header(PERMISSIONS, DEBUG)).andExpect(status().isForbidden());
        verifyNoInteractions(service);
        mvc.perform(post(PATH + "/{id}/debug", id).header(PERMISSIONS, DEBUG)).andExpect(status().isOk());
        verify(service).debugEndpoint(any(), eq(id), isNull());
    }

    /** 创建、修改和删除应传递请求内容与目标编号。 */
    @Test
    void managementRoutes() throws Exception {
        UUID id = UUID.randomUUID();
        String body = "{\"endpointCode\":\"order\"}";
        mvc.perform(post(PATH).header(PERMISSIONS, MANAGE).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        verify(service).createEndpoint(any(), argThat(req -> "order".equals(req.endpointCode())));
        mvc.perform(put(PATH + "/{id}", id).header(PERMISSIONS, MANAGE)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk());
        verify(service).updateEndpoint(any(), eq(id), argThat(req -> "order".equals(req.endpointCode())));
        mvc.perform(delete(PATH + "/{id}", id).header(PERMISSIONS, MANAGE)).andExpect(status().isOk());
        verify(service).deleteEndpoint(any(), eq(id));
    }
}
