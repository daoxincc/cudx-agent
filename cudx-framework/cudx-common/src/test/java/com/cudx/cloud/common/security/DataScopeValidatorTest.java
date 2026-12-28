package com.cudx.cloud.common.security;

import com.cudx.cloud.common.exception.BusinessException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * {@link DataScopeValidator} 数据权限与防跨组织越权（IDOR）单元测试。
 */
class DataScopeValidatorTest {

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
    }

    @Test
    @DisplayName("管理员与 ALL 数据范围可访问任意组织与其他创建人的数据")
    void assertCanAccess_allowsAdminAndAllScope() {
        UUID orgA = UUID.randomUUID();
        UUID orgB = UUID.randomUUID();

        UserContextHolder.set(new UserContext(
                "u-admin", "admin", "tenant-1",
                Set.of("ADMIN"), Set.of(), true,
                orgA.toString(), "ORG_A", DataScopeType.SELF, Set.of(orgA.toString())
        ));
        assertDoesNotThrow(() -> DataScopeValidator.assertCanAccess(orgB, "other-user"));

        UserContextHolder.set(new UserContext(
                "u-all", "manager", "tenant-1",
                Set.of("MANAGER"), Set.of(), false,
                orgA.toString(), "ORG_A", DataScopeType.ALL, Set.of()
        ));
        assertDoesNotThrow(() -> DataScopeValidator.assertCanAccess(orgB, "other-user"));
    }

    @Test
    @DisplayName("未认证上下文必须执行 Fail-Closed 拒绝访问与写入")
    void unauthenticatedContext_failsClosed() {
        UUID orgA = UUID.randomUUID();
        BusinessException accessEx = assertThrows(BusinessException.class,
                () -> DataScopeValidator.assertCanAccess(orgA, "u-1"));
        assertEquals(401, accessEx.getCode());

        BusinessException writeEx = assertThrows(BusinessException.class,
                () -> DataScopeValidator.resolveWritableOrgId(orgA));
        assertEquals(401, writeEx.getCode());
    }

    @Test
    @DisplayName("SELF 数据范围同时兼容 userId 与 username 创建人匹配，并拒绝空创建人历史记录")
    void assertCanAccess_enforcesSelfScope() {
        UUID activeOrg = UUID.randomUUID();
        UUID otherOrg = UUID.randomUUID();

        UserContextHolder.set(new UserContext(
                "u-1", "alice", "tenant-1",
                Set.of("USER"), Set.of(), false,
                activeOrg.toString(), "DEPT_A", DataScopeType.SELF, Set.of(activeOrg.toString())
        ));

        assertDoesNotThrow(() -> DataScopeValidator.assertCanAccess(activeOrg, "u-1"));
        assertDoesNotThrow(() -> DataScopeValidator.assertCanAccess(activeOrg, "alice"));
        assertDoesNotThrow(() -> DataScopeValidator.assertCanAccess(null, "u-1"));

        BusinessException diffUser = assertThrows(BusinessException.class,
                () -> DataScopeValidator.assertCanAccess(activeOrg, "u-2"));
        assertEquals(403, diffUser.getCode());

        BusinessException diffOrg = assertThrows(BusinessException.class,
                () -> DataScopeValidator.assertCanAccess(otherOrg, "u-1"));
        assertEquals(403, diffOrg.getCode());
    }

    @Test
    @DisplayName("ORG_AND_CHILD 与 CUSTOM 数据范围校验授权组织、禁止空配置升格，并允许本人操作本激活组织新建记录")
    void assertCanAccess_enforcesAllowedOrgsScope() {
        UUID orgRoot = UUID.randomUUID();
        UUID orgChild = UUID.randomUUID();
        UUID orgOutside = UUID.randomUUID();

        UserContextHolder.set(new UserContext(
                "u-lead", "lead", "tenant-1",
                Set.of("DEPT_LEAD"), Set.of(), false,
                orgRoot.toString(), "DEPT_ROOT", DataScopeType.ORG_AND_CHILD,
                Set.of(orgRoot.toString(), orgChild.toString())
        ));

        assertDoesNotThrow(() -> DataScopeValidator.assertCanAccess(orgChild, "u-subordinate"));
        assertDoesNotThrow(() -> DataScopeValidator.assertCanAccess(null, "u-lead"));

        BusinessException outsideOrg = assertThrows(BusinessException.class,
                () -> DataScopeValidator.assertCanAccess(orgOutside, "u-lead"));
        assertEquals(403, outsideOrg.getCode());

        BusinessException nullOrgOtherUser = assertThrows(BusinessException.class,
                () -> DataScopeValidator.assertCanAccess(null, "u-other"));
        assertEquals(403, nullOrgOtherUser.getCode());

        BusinessException nullOrgNullCreator = assertThrows(BusinessException.class,
                () -> DataScopeValidator.assertCanAccess(null, null));
        assertEquals(403, nullOrgNullCreator.getCode());

        // CUSTOM 仅勾选了 orgChild（未包含当前激活组织 orgRoot）：允许本人操作在 orgRoot 新建的数据，但拒绝他人 orgRoot 数据
        UserContextHolder.set(new UserContext(
                "u-custom", "carol", "tenant-1",
                Set.of("CUSTOM_ROLE"), Set.of(), false,
                orgRoot.toString(), "DEPT_ROOT", DataScopeType.CUSTOM,
                Set.of(orgChild.toString())
        ));
        assertDoesNotThrow(() -> DataScopeValidator.assertCanAccess(orgChild, "u-other"));
        assertDoesNotThrow(() -> DataScopeValidator.assertCanAccess(orgRoot, "u-custom"));
        BusinessException customOtherInActive = assertThrows(BusinessException.class,
                () -> DataScopeValidator.assertCanAccess(orgRoot, "u-other"));
        assertEquals(403, customOtherInActive.getCode());

        // CUSTOM 空配置绝不静默升格为 activeOrg 全量权限
        UserContext emptyCustom = new UserContext(
                "u-empty", "dave", "tenant-1",
                Set.of("CUSTOM_EMPTY"), Set.of(), false,
                orgRoot.toString(), "DEPT_ROOT", DataScopeType.CUSTOM, Set.of()
        );
        assertEquals(Set.of(), emptyCustom.allowedOrgUuids());
        UserContextHolder.set(emptyCustom);
        BusinessException emptyCustomDenied = assertThrows(BusinessException.class,
                () -> DataScopeValidator.assertCanAccess(orgRoot, "u-other"));
        assertEquals(403, emptyCustomDenied.getCode());
    }

    @Test
    @DisplayName("resolveWritableOrgId 未指定组织时默认落库到当前激活组织，越权指定其他组织时拒绝")
    void resolveWritableOrgId_enforcesWriteBoundary() {
        UUID activeOrg = UUID.randomUUID();
        UUID childOrg = UUID.randomUUID();
        UUID foreignOrg = UUID.randomUUID();

        UserContextHolder.set(new UserContext(
                "u-1", "alice", "tenant-1",
                Set.of("USER"), Set.of(), false,
                activeOrg.toString(), "DEPT_A", DataScopeType.SELF, Set.of(activeOrg.toString())
        ));
        assertEquals(activeOrg, DataScopeValidator.resolveWritableOrgId(null));
        assertEquals(activeOrg, DataScopeValidator.resolveWritableOrgId(activeOrg));
        BusinessException selfForbidden = assertThrows(BusinessException.class,
                () -> DataScopeValidator.resolveWritableOrgId(childOrg));
        assertEquals(403, selfForbidden.getCode());

        UserContextHolder.set(new UserContext(
                "u-lead", "lead", "tenant-1",
                Set.of("LEAD"), Set.of(), false,
                activeOrg.toString(), "DEPT_A", DataScopeType.ORG_AND_CHILD,
                Set.of(activeOrg.toString(), childOrg.toString())
        ));
        assertEquals(childOrg, DataScopeValidator.resolveWritableOrgId(childOrg));
        BusinessException scopeForbidden = assertThrows(BusinessException.class,
                () -> DataScopeValidator.resolveWritableOrgId(foreignOrg));
        assertEquals(403, scopeForbidden.getCode());

        // CUSTOM 未包含当前激活组织：业务创建（null 与显式 activeOrg）保持一致放行，组织管理 assertManageableOrg 严格拒绝
        UserContextHolder.set(new UserContext(
                "u-custom", "carol", "tenant-1",
                Set.of("CUSTOM_ROLE"), Set.of(), false,
                activeOrg.toString(), "DEPT_A", DataScopeType.CUSTOM,
                Set.of(childOrg.toString())
        ));
        assertEquals(activeOrg, DataScopeValidator.resolveWritableOrgId(null));
        assertEquals(activeOrg, DataScopeValidator.resolveWritableOrgId(activeOrg));
        assertEquals(childOrg, DataScopeValidator.resolveWritableOrgId(childOrg));
        assertDoesNotThrow(() -> DataScopeValidator.assertManageableOrg(childOrg));
        BusinessException manageActiveDenied = assertThrows(BusinessException.class,
                () -> DataScopeValidator.assertManageableOrg(activeOrg));
        assertEquals(403, manageActiveDenied.getCode());
    }
}
