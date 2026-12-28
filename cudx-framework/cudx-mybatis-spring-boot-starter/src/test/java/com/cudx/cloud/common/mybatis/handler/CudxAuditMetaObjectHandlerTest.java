package com.cudx.cloud.common.mybatis.handler;

import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import org.apache.ibatis.reflection.MetaObject;
import org.apache.ibatis.reflection.SystemMetaObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link CudxAuditMetaObjectHandler} 单元测试。
 */
class CudxAuditMetaObjectHandlerTest {

    private final CudxAuditMetaObjectHandler handler = new CudxAuditMetaObjectHandler();

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
    }

    @Test
    @DisplayName("insertFill：有登录上下文时自动填充 userId 与当前时间，且不覆盖显式传入的非空值")
    void insertFill_usesAuthenticatedUserIdAndPreservesExplicitValues() {
        UserContextHolder.set(new UserContext(
                "u-1001", "alice", "default",
                Set.of("USER"), Set.of(), false,
                null, null, DataScopeType.SELF, Set.of()
        ));

        FullAuditEntity empty = new FullAuditEntity();
        handler.insertFill(SystemMetaObject.forObject(empty));
        assertNotNull(empty.getCreatedAt());
        assertNotNull(empty.getUpdatedAt());
        assertEquals("u-1001", empty.getCreatedBy());
        assertEquals("u-1001", empty.getUpdatedBy());

        // 显式传入的值不得被覆盖
        OffsetDateTime fixedTime = OffsetDateTime.parse("2026-01-01T00:00:00+08:00");
        FullAuditEntity explicit = new FullAuditEntity();
        explicit.setCreatedAt(fixedTime);
        explicit.setCreatedBy("custom-actor");
        handler.insertFill(SystemMetaObject.forObject(explicit));
        assertEquals(fixedTime, explicit.getCreatedAt());
        assertEquals("custom-actor", explicit.getCreatedBy());
        assertNotNull(explicit.getUpdatedAt());
        assertEquals("u-1001", explicit.getUpdatedBy());
    }

    @Test
    @DisplayName("insertFill：无登录上下文时兜底填充 system")
    void insertFill_fallsBackToSystemWhenNoUserContext() {
        UserContextHolder.clear();
        FullAuditEntity entity = new FullAuditEntity();
        handler.insertFill(SystemMetaObject.forObject(entity));
        assertEquals(CudxAuditMetaObjectHandler.SYSTEM_OPERATOR, entity.getCreatedBy());
        assertEquals(CudxAuditMetaObjectHandler.SYSTEM_OPERATOR, entity.getUpdatedBy());
    }

    @Test
    @DisplayName("updateFill：刷新 updatedAt 与已登录用户 updatedBy，无上下文时保留原非空 updatedBy")
    void updateFill_refreshesUpdatedAtAndOperatorSafely() {
        OffsetDateTime oldTime = OffsetDateTime.parse("2026-01-01T00:00:00+08:00");
        FullAuditEntity entity = new FullAuditEntity();
        entity.setUpdatedAt(oldTime);
        entity.setUpdatedBy("u-old");

        // 有登录用户时刷新为新用户
        UserContextHolder.set(new UserContext(
                "u-2002", "bob", "default",
                Set.of("USER"), Set.of(), false,
                null, null, DataScopeType.SELF, Set.of()
        ));
        MetaObject mo = SystemMetaObject.forObject(entity);
        handler.updateFill(mo);
        assertTrue(entity.getUpdatedAt().isAfter(oldTime));
        assertEquals("u-2002", entity.getUpdatedBy());

        // 无登录上下文时：保留原非空 updatedBy，不误覆盖为 system
        UserContextHolder.clear();
        handler.updateFill(mo);
        assertEquals("u-2002", entity.getUpdatedBy());

        // 无登录上下文且原 updatedBy 为空时：兜底 system
        entity.setUpdatedBy(null);
        handler.updateFill(mo);
        assertEquals(CudxAuditMetaObjectHandler.SYSTEM_OPERATOR, entity.getUpdatedBy());
    }

    static class FullAuditEntity {
        private OffsetDateTime createdAt;
        private OffsetDateTime updatedAt;
        private String createdBy;
        private String updatedBy;

        public OffsetDateTime getCreatedAt() {
            return createdAt;
        }

        public void setCreatedAt(OffsetDateTime createdAt) {
            this.createdAt = createdAt;
        }

        public OffsetDateTime getUpdatedAt() {
            return updatedAt;
        }

        public void setUpdatedAt(OffsetDateTime updatedAt) {
            this.updatedAt = updatedAt;
        }

        public String getCreatedBy() {
            return createdBy;
        }

        public void setCreatedBy(String createdBy) {
            this.createdBy = createdBy;
        }

        public String getUpdatedBy() {
            return updatedBy;
        }

        public void setUpdatedBy(String updatedBy) {
            this.updatedBy = updatedBy;
        }
    }
}
