package com.cudx.cloud.admin.controller;

import com.cudx.cloud.admin.service.TokenQuotaService;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.exception.CommonErrorCode;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** 配额接口的租户边界和查询参数契约。 */
class TokenQuotaControllerTest {
    private final TokenQuotaService service = mock(TokenQuotaService.class);
    private final TokenQuotaController controller = new TokenQuotaController(service);
    private final UUID org = UUID.randomUUID();

    /** 清理请求上下文。 */
    @AfterEach
    void clear() {
        UserContextHolder.clear();
    }

    /**
     * 建立当前用户上下文。
     * @param tenant 租户标识
     */
    private void login(String tenant) {
        UserContextHolder.set(new UserContext("u", "editor", tenant, Set.of("role"), Set.of(),
                false, org.toString(), "org", DataScopeType.ALL, Set.of()));
    }

    /** 未登录时不能访问个人配额或删除策略。 */
    @Test
    void missingSessionRejectsReadAndWrite() {
        assertThrows(BusinessException.class, controller::myQuota);
        assertThrows(BusinessException.class, () -> controller.deletePolicy(org));
        verifyNoInteractions(service);
    }

    /** 已登录但租户为空，不允许落入默认租户。 */
    @Test
    void missingTenantRejectsReadAndWrite() {
        login(" ");
        assertEquals(CommonErrorCode.AUTH_TENANT_MISSING.messageCode(),
                assertThrows(BusinessException.class, () -> controller.toggleStatus(org, Map.of("status", "ACTIVE")))
                        .getMessageCode());
        assertThrows(BusinessException.class, controller::myQuota);
        verifyNoInteractions(service);
    }

    /** 配额与策略操作传递当前租户、组织和操作者。 */
    @Test
    void forwardsIdentityAndPolicyChanges() {
        login(" team ");
        UUID id = UUID.randomUUID();
        var request = mock(TokenQuotaService.QuotaPolicySaveRequest.class);
        controller.myQuota();
        controller.createPolicy(request);
        controller.updatePolicy(id, request);
        controller.toggleStatus(id, Map.of("status", "DISABLED"));
        controller.deletePolicy(id);
        verify(service).getMyQuota("team", "u", org, List.of("role"));
        verify(service).createPolicy("team", "editor", request);
        verify(service).updatePolicy("team", id, request);
        verify(service).togglePolicyStatus("team", id, "DISABLED");
        verify(service).deletePolicy("team", id);
    }

    /** 未指定分页条件时使用统一默认值，空白账期按日处理。 */
    @Test
    void appliesQueryDefaults() {
        login("team");
        controller.pagePolicies(new TokenQuotaController.PolicyQueryParam(null, null, null, null, null));
        controller.pageLedger(new TokenQuotaController.LedgerQueryParam(null, " ", null, null, null, null));
        controller.pageLogs(new TokenQuotaController.LogQueryParam(null, null, null, null, null, null, null, null));
        verify(service).pagePolicies("team", new TokenQuotaService.QuotaPolicyQuery(null, null, null, 1, 20));
        verify(service).pageLedger("team", new TokenQuotaService.UsageLedgerQuery(null, "DAILY", null, null, 1, 20));
        verify(service).pageUsageLogs("team",
                new TokenQuotaService.UsageLogQuery(null, null, null, null, null, null, 1, 20));
    }

    /** 自定义分页、过滤条件和账期完整传递。 */
    @Test
    void preservesExplicitFilters() {
        login("team");
        controller.pagePolicies(new TokenQuotaController.PolicyQueryParam(null, "abc", "ACTIVE", 2, 7));
        controller.pageLedger(new TokenQuotaController.LedgerQueryParam(null, "MONTHLY", "202601", "abc", 3, 8));
        controller.pageLogs(new TokenQuotaController.LogQueryParam(null, org, "u", "bot", null, null, 4, 9));
        verify(service).pagePolicies("team", new TokenQuotaService.QuotaPolicyQuery(null, "abc", "ACTIVE", 2, 7));
        verify(service).pageLedger("team",
                new TokenQuotaService.UsageLedgerQuery(null, "MONTHLY", "202601", "abc", 3, 8));
        verify(service).pageUsageLogs("team",
                new TokenQuotaService.UsageLogQuery(null, org, "u", "bot", null, null, 4, 9));
    }
}
