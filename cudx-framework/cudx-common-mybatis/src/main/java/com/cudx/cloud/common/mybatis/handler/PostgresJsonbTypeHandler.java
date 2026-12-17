package com.cudx.cloud.common.mybatis.handler;

import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;

/**
 * PostgreSQL {@code JSONB} 字段通用 MyBatis TypeHandler（映射为原始 JSON 字符串）。
 * <p>
 * 使用标准 JDBC {@link Types#OTHER} 传递 JSON 文本，PostgreSQL JDBC 驱动自动识别为 {@code jsonb}，
 * 无需在编译期强绑定驱动私有类。
 */
public class PostgresJsonbTypeHandler extends BaseTypeHandler<String> {

    /**
     * 将 JSON 字符串以 {@link Types#OTHER} 写入 PostgreSQL {@code jsonb} 列。
     */
    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, String parameter, JdbcType jdbcType) throws SQLException {
        ps.setObject(i, parameter, Types.OTHER);
    }

    /** 按列名读取 JSONB 字符串。 */
    @Override
    public String getNullableResult(ResultSet rs, String columnName) throws SQLException {
        return rs.getString(columnName);
    }

    /** 按列索引读取 JSONB 字符串。 */
    @Override
    public String getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        return rs.getString(columnIndex);
    }

    /** 从存储过程结果读取 JSONB 字符串。 */
    @Override
    public String getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        return cs.getString(columnIndex);
    }
}
