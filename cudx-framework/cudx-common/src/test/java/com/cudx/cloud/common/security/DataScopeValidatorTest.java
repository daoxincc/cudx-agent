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
    @DisplayName("SELF 数据范围仅允许访问当前用户在当前激活组织下的数据")
    void assertCanAccess_enforcesSelfScope() {
        UUID activeOrg = UUID.randomUUID();
        UUID otherOrg = UUID.randomUUID();

        UserContextHolder.set(new UserContext(
                "u-1", "alice", "tenant-1",
                Set.of("USER"), Set.of(), false,
                activeOrg.toString(), "DEPT_A", DataScopeType.SELF, Set.of(activeOrg.toString())
        ));

        assertDoesNotThrow(() -> DataScopeValidator.assertCanAccess(activeOrg, "u-1"));
        assertDoesNotThrow(() -> DataScopeValidator.assertCanAccess(null, "u-1"));

        BusinessException diffUser = assertThrows(BusinessException.class,
                () -> DataScopeValidator.assertCanAccess(activeOrg, "u-2"));
        assertEquals(403, diffUser.getCode());

        BusinessException diffOrg = assertThrows(BusinessException.class,
                () -> DataScopeValidator.assertCanAccess(otherOrg, "u-1"));
        assertEquals(403, diffOrg.getCode());
    }

    @Test
    @DisplayName("ORG_AND_CHILD 数据范围允许访问授权组织集合内数据，拦截范围外组织")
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
    }
}
