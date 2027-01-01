package com.cudx.cloud.integration.controller;

import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.web.CommonGlobalExceptionHandler;
import com.cudx.cloud.common.web.SecurityPermissionInterceptor;
import com.cudx.cloud.integration.dto.IntegrationLogQuery;
import com.cudx.cloud.integration.dto.IntegrationSystemSaveRequest;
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

import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 验证外部系统和调用日志控制器的权限、租户传递及参数绑定。 */
@SpringBootTest(classes = {IntegrationSystemController.class, IntegrationLogController.class}, webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"spring.cloud.nacos.config.enabled=false", "spring.cloud.nacos.discovery.enabled=false"})
class IntegrationManagementControllerTest {

    private static final String SYSTEMS = "/integration/systems";
    private static final String LOGS = "/integration/logs";
    private static final String PERMISSIONS = AuthHeaderConstants.HEADER_USER_PERMISSIONS;
    private static final String READ = "menu:system:integration";
    private static final String MANAGE = "integration:system:manage";
    private static final String HISTORY = "menu:system:integration-logs";
    private static final String RETRY = "integration:log:retry";
    private static final String BODY = """
            {"systemCode":"orders","systemName":"订单","timeoutMs":5000}
            """;

    @Autowired
    private IntegrationSystemController systems;
    @Autowired
    private IntegrationLogController logs;
    @MockitoBean
    private IntegrationService service;
    private MockMvc mvc;

    /** 绑定用户、租户和实际权限拦截器。 */
    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(systems, logs)
                .defaultRequest(get("/").header(AuthHeaderConstants.HEADER_USER_ID, "alice")
                        .header(AuthHeaderConstants.HEADER_TENANT_ID, "tenant-a"))
                .addInterceptors(new SecurityPermissionInterceptor())
                .setControllerAdvice(new CommonGlobalExceptionHandler()).build();
    }

    /** 系统查询传递关键字与当前身份。 */
    @Test
    void listSystems() throws Exception {
        mvc.perform(get(SYSTEMS).header(PERMISSIONS, READ).param("keyword", "orders")).andExpect(status().isOk());
        verify(service).listSystems(currentUser(), eq("orders"));
    }

    /** 只读用户不能修改连接或发起连接测试。 */
    @Test
    void rejectReadOnlyMutations() throws Exception {
        UUID id = UUID.randomUUID();
        mvc.perform(post(SYSTEMS).header(PERMISSIONS, READ).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isForbidden());
        mvc.perform(put(SYSTEMS + "/{id}", id).header(PERMISSIONS, READ)
                .contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isForbidden());
        mvc.perform(delete(SYSTEMS + "/{id}", id).header(PERMISSIONS, READ)).andExpect(status().isForbidden());
        mvc.perform(post(SYSTEMS + "/{id}/test", id).header(PERMISSIONS, READ)).andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    /** 管理操作保留请求内容与目标系统。 */
    @Test
    void manageSystems() throws Exception {
        UUID id = UUID.randomUUID();
        IntegrationSystemSaveRequest req = new IntegrationSystemSaveRequest("orders", "订单", null, null,
                null, null, 5000, null, null);
        mvc.perform(post(SYSTEMS).header(PERMISSIONS, MANAGE).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isOk());
        verify(service).createSystem(currentUser(), eq(req));
        mvc.perform(put(SYSTEMS + "/{id}", id).header(PERMISSIONS, MANAGE)
                .contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isOk());
        verify(service).updateSystem(currentUser(), eq(id), eq(req));
        mvc.perform(post(SYSTEMS + "/{id}/test", id).header(PERMISSIONS, MANAGE)).andExpect(status().isOk());
        verify(service).testSystemConnection(currentUser(), eq(id));
        mvc.perform(delete(SYSTEMS + "/{id}", id).header(PERMISSIONS, MANAGE)).andExpect(status().isOk());
        verify(service).deleteSystem(currentUser(), eq(id));
    }

    /** 日志默认不限制成功状态，显式传入失败条件时保留全部过滤参数。 */
    @Test
    void logFilters() throws Exception {
        mvc.perform(get(LOGS).header(PERMISSIONS, HISTORY)).andExpect(status().isOk());
        verify(service).pageLogs(currentUser(), eq(new IntegrationLogQuery(null, null, null, null, 1, 20)));
        mvc.perform(get(LOGS).header(PERMISSIONS, HISTORY).param("keyword", "orders").param("protocol", "REST")
                .param("callerModule", "FLOW").param("success", "false").param("pageNum", "2").param("pageSize", "8"))
                .andExpect(status().isOk());
        verify(service).pageLogs(currentUser(), eq(new IntegrationLogQuery("orders", "REST", "FLOW", false, 2, 8)));
    }

    /** 系统菜单、日志菜单、重试操作分别鉴权。 */
    @Test
    void separatePermissions() throws Exception {
        mvc.perform(get(SYSTEMS).header(PERMISSIONS, HISTORY)).andExpect(status().isForbidden());
        mvc.perform(get(LOGS).header(PERMISSIONS, READ)).andExpect(status().isForbidden());
        mvc.perform(post(LOGS + "/{id}/retry", UUID.randomUUID()).header(PERMISSIONS, HISTORY))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    /** 仅重试指定的调用记录。 */
    @Test
    void retryLog() throws Exception {
        UUID id = UUID.randomUUID();
        mvc.perform(post(LOGS + "/{id}/retry", id).header(PERMISSIONS, RETRY)).andExpect(status().isOk());
        verify(service).retryLog(currentUser(), eq(id));
    }

    /**
     * 校验控制器传给业务层的身份。
     * @return 当前用户的参数匹配占位符
     */
    private UserContext currentUser() {
        return argThat(user -> "tenant-a".equals(user.tenantId()) && "alice".equals(user.userId()));
    }
}
