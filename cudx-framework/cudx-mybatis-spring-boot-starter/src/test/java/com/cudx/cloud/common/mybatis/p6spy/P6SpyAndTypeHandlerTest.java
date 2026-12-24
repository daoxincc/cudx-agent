package com.cudx.cloud.common.mybatis.p6spy;

import com.cudx.cloud.common.mybatis.handler.PostgresJsonbTypeHandler;
import com.cudx.cloud.common.mybatis.handler.PostgresOffsetDateTimeTypeHandler;
import com.cudx.cloud.common.mybatis.handler.PostgresUuidTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * P6Spy 日志格式化、数据源关闭包装与 PostgreSQL 自定义 TypeHandler 单元测试。
 */
class P6SpyAndTypeHandlerTest {

    private interface CloseableDataSource extends DataSource, AutoCloseable {
    }

    @Test
    @DisplayName("CudxP6SpyLogFormat 应压缩多行 SQL 并跳过空白语句")
    void p6SpyLogFormat_compactsSqlAndSkipsBlank() {
        CudxP6SpyLogFormat format = new CudxP6SpyLogFormat();
        assertEquals("", format.formatMessage(1, "", 5L, "statement", "", null, ""));
        assertEquals("", format.formatMessage(1, "", 5L, "statement", "", "   \n  ", ""));
        assertEquals("Execute SQL (12ms): SELECT id FROM sys_user WHERE id = '1'",
                format.formatMessage(1, "", 12L, "statement", "", "SELECT id\n  FROM sys_user\tWHERE id = '1'", ""));
    }

    @Test
    @DisplayName("CudxP6DataSource 关闭时应优雅关闭底层 AutoCloseable 连接池")
    void p6DataSource_closesDelegateIfAutoCloseable() throws Exception {
        CloseableDataSource closeableDs = mock(CloseableDataSource.class);
        try (CudxP6DataSource wrapper = new CudxP6DataSource(closeableDs)) {
            wrapper.close();
        }
        verify(closeableDs, org.mockito.Mockito.atLeastOnce()).close();

        DataSource plainDs = mock(DataSource.class);
        CudxP6DataSource nonCloseable = new CudxP6DataSource(plainDs);
        nonCloseable.close();
    }

    @Test
    @DisplayName("Postgres JSONB / UUID / OffsetDateTime TypeHandler 应完整支持参数写入与多方式读取")
    void postgresTypeHandlers_allReadWriteMethods() throws Exception {
        PreparedStatement ps = mock(PreparedStatement.class);
        ResultSet rs = mock(ResultSet.class);
        CallableStatement cs = mock(CallableStatement.class);

        // JSONB
        PostgresJsonbTypeHandler jsonb = new PostgresJsonbTypeHandler();
        jsonb.setNonNullParameter(ps, 1, "{\"a\":1}", JdbcType.OTHER);
        verify(ps).setObject(1, "{\"a\":1}", Types.OTHER);
        when(rs.getString("cfg")).thenReturn("{\"k\":\"v\"}");
        when(rs.getString(1)).thenReturn("{\"k\":\"v2\"}");
        when(cs.getString(1)).thenReturn("{\"k\":\"v3\"}");
        assertEquals("{\"k\":\"v\"}", jsonb.getNullableResult(rs, "cfg"));
        assertEquals("{\"k\":\"v2\"}", jsonb.getNullableResult(rs, 1));
        assertEquals("{\"k\":\"v3\"}", jsonb.getNullableResult(cs, 1));

        // UUID
        UUID id = UUID.randomUUID();
        PostgresUuidTypeHandler uuid = new PostgresUuidTypeHandler();
        uuid.setNonNullParameter(ps, 2, id, JdbcType.OTHER);
        verify(ps).setObject(2, id, Types.OTHER);
        when(rs.getObject("id")).thenReturn(id);
        when(rs.getObject(2)).thenReturn(id.toString());
        when(cs.getObject(2)).thenReturn(null);
        assertEquals(id, uuid.getNullableResult(rs, "id"));
        assertEquals(id, uuid.getNullableResult(rs, 2));
        assertNull(uuid.getNullableResult(cs, 2));

        // OffsetDateTime（UTC -> +08:00）
        OffsetDateTime utc = OffsetDateTime.of(2026, 12, 24, 6, 0, 0, 0, ZoneOffset.UTC);
        PostgresOffsetDateTimeTypeHandler odt = new PostgresOffsetDateTimeTypeHandler();
        odt.setNonNullParameter(ps, 3, utc, JdbcType.TIMESTAMP_WITH_TIMEZONE);
        verify(ps).setObject(3, utc);
        when(rs.getObject("created_at", OffsetDateTime.class)).thenReturn(utc);
        when(rs.getObject(3, OffsetDateTime.class)).thenReturn(null);
        when(cs.getObject(3, OffsetDateTime.class)).thenReturn(utc);

        OffsetDateTime shanghai = odt.getNullableResult(rs, "created_at");
        assertEquals(ZoneOffset.ofHours(8), shanghai.getOffset());
        assertEquals(14, shanghai.getHour());
        assertNull(odt.getNullableResult(rs, 3));
        assertEquals(ZoneOffset.ofHours(8), odt.getNullableResult(cs, 3).getOffset());
    }
}
