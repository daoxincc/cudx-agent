package com.cudx.cloud.common.mybatis.handler;

import com.cudx.cloud.common.config.CudxTimeZoneAutoConfiguration;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.MappedTypes;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;

/**
 * PostgreSQL {@code TIMESTAMPTZ} 与 Java {@link OffsetDateTime} 统一东八区类型处理器。
 * <p>
 * {@code pgjdbc} 按 JDBC 规范将 {@code TIMESTAMPTZ} 读取为 {@link OffsetDateTime} 时默认附带 {@code ZoneOffset.UTC}（{@code Z}）。
 * 本处理器在不改变绝对时刻的前提下，将读取结果统一转换为东八区（{@code Asia/Shanghai} / {@code +08:00}）偏移，
 * 使后端实体、CSV/JSON 合规导出与日志打印保持一致的东八区时间表示。
 */
@MappedTypes(OffsetDateTime.class)
public class PostgresOffsetDateTimeTypeHandler extends BaseTypeHandler<OffsetDateTime> {

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, OffsetDateTime parameter, JdbcType jdbcType)
            throws SQLException {
        ps.setObject(i, parameter);
    }

    @Override
    public OffsetDateTime getNullableResult(ResultSet rs, String columnName) throws SQLException {
        return toShanghaiOffset(rs.getObject(columnName, OffsetDateTime.class));
    }

    @Override
    public OffsetDateTime getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        return toShanghaiOffset(rs.getObject(columnIndex, OffsetDateTime.class));
    }

    @Override
    public OffsetDateTime getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        return toShanghaiOffset(cs.getObject(columnIndex, OffsetDateTime.class));
    }

    private OffsetDateTime toShanghaiOffset(OffsetDateTime raw) {
        if (raw == null) {
            return null;
        }
        return raw.atZoneSameInstant(CudxTimeZoneAutoConfiguration.DEFAULT_ZONE_ID).toOffsetDateTime();
    }
}
