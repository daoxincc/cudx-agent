package com.cudx.cloud.common.mybatis.interceptor;

import com.cudx.cloud.common.audit.AuditSanitizer;
import com.cudx.cloud.common.audit.AuditSqlCaptureContext;
import com.cudx.cloud.common.mybatis.handler.PostgresUuidTypeHandler;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.ParameterMapping;
import org.apache.ibatis.mapping.ParameterMode;
import org.apache.ibatis.mapping.SqlCommandType;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.transaction.Transaction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link AuditSqlCaptureInterceptor} SQL 审计自动采集拦截器单元测试。
 */
@ExtendWith(MockitoExtension.class)
class AuditSqlCaptureInterceptorTest {

    private final AuditSqlCaptureInterceptor interceptor = new AuditSqlCaptureInterceptor();
    private final Configuration configuration = new Configuration();

    {
        configuration.getTypeHandlerRegistry().register(UUID.class, PostgresUuidTypeHandler.class);
    }

    @Mock
    private Executor executor;
    @Mock
    private MappedStatement mappedStatement;
    @Mock
    private Transaction transaction;
    @Mock
    private Connection connection;
    @Mock
    private PreparedStatement preparedStatement;
    @Mock
    private ResultSet resultSet;
    @Mock
    private ResultSetMetaData resultSetMetaData;

    /** 测试用实体 POJO。 */
    public static class SampleUser {
        private UUID id;
        private String username;
        private String password;
        private String phone;
        private OffsetDateTime createdAt;

        public UUID getId() {
            return id;
        }

        public void setId(UUID id) {
            this.id = id;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }

        public String getPhone() {
            return phone;
        }

        public void setPhone(String phone) {
            this.phone = phone;
        }

        public OffsetDateTime getCreatedAt() {
            return createdAt;
        }

        public void setCreatedAt(OffsetDateTime createdAt) {
            this.createdAt = createdAt;
        }
    }

    @AfterEach
    void tearDown() {
        while (AuditSqlCaptureContext.current() != null) {
            AuditSqlCaptureContext.pop();
        }
    }

    @Test
    @DisplayName("未激活上下文、跳过会话、SELECT 语句及 audit_center 审计表应零开销直接透传")
    void intercept_skipsWhenInactiveSelectOrAuditTable() throws Throwable {
        when(executor.update(mappedStatement, null)).thenReturn(1);

        // 未激活上下文
        assertEquals(1, interceptor.intercept(newUpdateInvocation(null)));

        // 跳过会话
        AuditSqlCaptureContext.push("test", false);
        AuditSqlCaptureContext.skip();
        assertEquals(1, interceptor.intercept(newUpdateInvocation(null)));
        AuditSqlCaptureContext.pop();

        // SELECT 语句
        AuditSqlCaptureContext.push("test", false);
        when(mappedStatement.getSqlCommandType()).thenReturn(SqlCommandType.SELECT);
        assertEquals(1, interceptor.intercept(newUpdateInvocation(null)));
        assertTrue(AuditSqlCaptureContext.current().getChanges().isEmpty());

        // audit_center.* 表防递归
        when(mappedStatement.getSqlCommandType()).thenReturn(SqlCommandType.INSERT);
        when(mappedStatement.getBoundSql(null)).thenReturn(
                new BoundSql(configuration, "INSERT INTO audit_center.audit_log (id) VALUES ('1')", List.of(), null));
        assertEquals(1, interceptor.intercept(newUpdateInvocation(null)));
        assertTrue(AuditSqlCaptureContext.current().getChanges().isEmpty());
    }

    @Test
    @DisplayName("INSERT 拦截应自动脱敏 SQL 参数、提取实体快照与业务主键")
    void intercept_insertWithSnapshotAndSanitization() throws Throwable {
        UUID userId = UUID.randomUUID();
        SampleUser user = new SampleUser();
        user.setId(userId);
        user.setUsername("alice's");
        user.setPassword("P@ss1234");
        user.setPhone("13812345678");
        user.setCreatedAt(OffsetDateTime.of(2026, 12, 24, 14, 0, 0, 0, ZoneOffset.ofHours(8)));

        String sql = "INSERT INTO sys_user (id, username, password, phone, created_at) VALUES (?, ?, ?, ?, ?)";
        List<ParameterMapping> mappings = List.of(
                new ParameterMapping.Builder(configuration, "id", UUID.class).build(),
                new ParameterMapping.Builder(configuration, "username", String.class).build(),
                new ParameterMapping.Builder(configuration, "password", String.class).build(),
                new ParameterMapping.Builder(configuration, "phone", String.class).build(),
                new ParameterMapping.Builder(configuration, "createdAt", OffsetDateTime.class).build()
        );
        BoundSql boundSql = new BoundSql(configuration, sql, mappings, user);

        when(mappedStatement.getSqlCommandType()).thenReturn(SqlCommandType.INSERT);
        when(mappedStatement.getBoundSql(user)).thenReturn(boundSql);
        when(mappedStatement.getConfiguration()).thenReturn(configuration);
        when(executor.update(mappedStatement, user)).thenReturn(1);

        AuditSqlCaptureContext.CaptureSession session = AuditSqlCaptureContext.push("新增用户", true);
        Object ret = interceptor.intercept(newUpdateInvocation(user));
        assertEquals(1, ret);

        assertEquals(1, session.getChanges().size());
        AuditSqlCaptureContext.CapturedSqlChange change = session.getChanges().getFirst();
        assertEquals("sys_user", change.bizTable());
        assertEquals("CREATE", change.action());
        assertEquals(userId.toString(), change.bizId());
        assertEquals(1, change.affectedRows());
        assertNull(change.beforeData());
        assertNotNull(change.afterData());
        assertEquals(AuditSanitizer.REDACTED, change.afterData().get("password"));
        assertEquals("138****5678", change.afterData().get("phone"));
        assertFalse(change.executedSql().contains("P@ss1234"));
        assertTrue(change.executedSql().contains(AuditSanitizer.REDACTED));
        assertTrue(change.executedSql().contains("alice''s"));
    }

    @Test
    @DisplayName("UPDATE 拦截应抓取变更前后行快照（含多行聚合）、脱敏敏感列并支持 Map(et) 参数")
    void intercept_updateWithBeforeAfterSnapshots() throws Throwable {
        UUID userId = UUID.randomUUID();
        SampleUser entity = new SampleUser();
        entity.setId(userId);
        entity.setPassword("new-secret");
        entity.setUsername("x".repeat(600));

        Map<String, Object> paramMap = new LinkedHashMap<>();
        paramMap.put("et", entity);
        paramMap.put("id", userId);

        String sql = "UPDATE sys_user SET password = ?, username = ?, status = ? WHERE (tenant_id = 'default') AND id = ?";
        List<ParameterMapping> mappings = List.of(
                new ParameterMapping.Builder(configuration, "et.password", String.class).build(),
                new ParameterMapping.Builder(configuration, "et.username", String.class).build(),
                new ParameterMapping.Builder(configuration, "status", Boolean.class).build(),
                new ParameterMapping.Builder(configuration, "id", UUID.class).build(),
                new ParameterMapping.Builder(configuration, "ignoredOut", String.class).mode(ParameterMode.OUT).build()
        );
        BoundSql boundSql = new BoundSql(configuration, sql, mappings, paramMap);
        boundSql.setAdditionalParameter("status", true);

        when(mappedStatement.getSqlCommandType()).thenReturn(SqlCommandType.UPDATE);
        when(mappedStatement.getBoundSql(paramMap)).thenReturn(boundSql);
        when(mappedStatement.getConfiguration()).thenReturn(configuration);
        when(executor.getTransaction()).thenReturn(transaction);
        when(transaction.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(anyString())).thenReturn(preparedStatement);
        when(preparedStatement.executeQuery()).thenReturn(resultSet);
        when(resultSet.getMetaData()).thenReturn(resultSetMetaData);
        when(resultSetMetaData.getColumnCount()).thenReturn(3);
        when(resultSetMetaData.getColumnLabel(1)).thenReturn("id");
        when(resultSetMetaData.getColumnLabel(2)).thenReturn("password");
        when(resultSetMetaData.getColumnLabel(3)).thenReturn("updated_at");
        // 第一次调用（beforeData）返回 1 行；第二次调用（afterData）返回 2 行验证多行聚合
        when(resultSet.next()).thenReturn(true, false, true, true, false);
        when(resultSet.getObject(1)).thenReturn(userId);
        when(resultSet.getObject(2)).thenReturn("old-secret");
        when(resultSet.getObject(3)).thenReturn(OffsetDateTime.now(ZoneOffset.UTC));
        when(executor.update(mappedStatement, paramMap)).thenReturn(2);

        AuditSqlCaptureContext.CaptureSession session = AuditSqlCaptureContext.push("更新用户", true);
        interceptor.intercept(newUpdateInvocation(paramMap));

        assertEquals(1, session.getChanges().size());
        AuditSqlCaptureContext.CapturedSqlChange change = session.getChanges().getFirst();
        assertEquals("UPDATE", change.action());
        assertEquals(userId.toString(), change.bizId());
        assertNotNull(change.beforeData());
        assertEquals(AuditSanitizer.REDACTED, change.beforeData().get("password"));
        assertNotNull(change.afterData());
        assertEquals(2, change.afterData().get("count"));
        assertTrue(change.executedSql().contains("..."));
        assertFalse(change.executedSql().contains("new-secret"));
    }

    @Test
    @DisplayName("DELETE 与非标准 SQL 回退正则提取表名时应正确推断动作与 WHERE 主键")
    void intercept_deleteAndFallbackRegexTableExtraction() throws Throwable {
        // 标准 DELETE 从 WHERE id 提取主键
        String delSql = "DELETE FROM sys_role WHERE id = ?";
        List<ParameterMapping> delMappings = List.of(
                new ParameterMapping.Builder(configuration, "id", String.class).build()
        );
        BoundSql delBoundSql = new BoundSql(configuration, delSql, delMappings, "12345678");
        when(mappedStatement.getSqlCommandType()).thenReturn(SqlCommandType.DELETE);
        when(mappedStatement.getBoundSql("12345678")).thenReturn(delBoundSql);
        when(mappedStatement.getConfiguration()).thenReturn(configuration);
        when(executor.update(mappedStatement, "12345678")).thenReturn(1);

        AuditSqlCaptureContext.CaptureSession session = AuditSqlCaptureContext.push("删除角色", false);
        interceptor.intercept(newUpdateInvocation("12345678"));
        assertEquals(1, session.getChanges().size());
        assertEquals("DELETE", session.getChanges().getFirst().action());
        assertEquals("12345678", session.getChanges().getFirst().bizId());

        // 不可被 JSqlParser 解析的方言 SQL 回退正则提取表名
        String rawDialectSql = "UPDATE \"custom_table\" SET payload = payload || '{}'::jsonb WHERE id = '87654321' RETURNING *";
        BoundSql dialectBoundSql = new BoundSql(configuration, rawDialectSql, List.of(), null);
        MappedStatement ms2 = mock(MappedStatement.class);
        when(ms2.getSqlCommandType()).thenReturn(SqlCommandType.UPDATE);
        when(ms2.getBoundSql(null)).thenReturn(dialectBoundSql);
        when(ms2.getConfiguration()).thenReturn(configuration);
        when(executor.update(ms2, null)).thenReturn(1);

        Method updateMethod = Executor.class.getMethod("update", MappedStatement.class, Object.class);
        interceptor.intercept(new Invocation(executor, updateMethod, new Object[]{ms2, null}));
        assertEquals(2, session.getChanges().size());
        assertEquals("custom_table", session.getChanges().get(1).bizTable());
        assertEquals("87654321", session.getChanges().get(1).bizId());
    }

    private Invocation newUpdateInvocation(Object param) throws NoSuchMethodException {
        Method updateMethod = Executor.class.getMethod("update", MappedStatement.class, Object.class);
        return new Invocation(executor, updateMethod, new Object[]{mappedStatement, param});
    }
}
