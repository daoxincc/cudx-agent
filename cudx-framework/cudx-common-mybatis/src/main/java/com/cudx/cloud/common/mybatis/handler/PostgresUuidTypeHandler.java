package com.cudx.cloud.common.mybatis.handler;

import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.UUID;

/**
 * PostgreSQL 原生 {@code uuid} 类型处理器，支持实体类直接使用 {@link UUID} 主键与业务关联 ID。
 */
public class PostgresUuidTypeHandler extends BaseTypeHandler<UUID> {

    /**
     * 向预编译语句绑定非空 {@link UUID} 参数（使用 {@link Types#OTHER} 适配 PostgreSQL 原生 uuid 类型）。
     *
     * @param ps        JDBC 预编译语句
     * @param i         参数位置索引（从 1 开始）
     * @param parameter UUID 参数值
     * @param jdbcType  JDBC 类型
     * @throws SQLException 绑定参数失败时抛出
     */
    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, UUID parameter, JdbcType jdbcType) throws SQLException {
        ps.setObject(i, parameter, Types.OTHER);
    }

    /**
     * 按列名从结果集中读取可空 {@link UUID} 值。
     *
     * @param rs         JDBC 结果集
     * @param columnName 列名
     * @return UUID 对象，数据库值为 NULL 时返回 {@code null}
     * @throws SQLException 读取结果集失败时抛出
     */
    @Override
    public UUID getNullableResult(ResultSet rs, String columnName) throws SQLException {
        return toUuid(rs.getObject(columnName));
    }

    /**
     * 按列索引从结果集中读取可空 {@link UUID} 值。
     *
     * @param rs          JDBC 结果集
     * @param columnIndex 列索引（从 1 开始）
     * @return UUID 对象，数据库值为 NULL 时返回 {@code null}
     * @throws SQLException 读取结果集失败时抛出
     */
    @Override
    public UUID getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        return toUuid(rs.getObject(columnIndex));
    }

    /**
     * 按列索引从存储过程调用结果中读取可空 {@link UUID} 值。
     *
     * @param cs          JDBC 存储过程语句
     * @param columnIndex 列索引（从 1 开始）
     * @return UUID 对象，数据库值为 NULL 时返回 {@code null}
     * @throws SQLException 读取结果失败时抛出
     */
    @Override
    public UUID getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        return toUuid(cs.getObject(columnIndex));
    }

    /**
     * 将数据库返回的原始对象安全转换为 {@link UUID}。
     *
     * @param value 数据库列原始对象
     * @return UUID 对象，入参为 {@code null} 时返回 {@code null}
     */
    private UUID toUuid(Object value) {
        if (value == null) {
            return null;
        }
        return value instanceof UUID u ? u : UUID.fromString(value.toString());
    }
}
