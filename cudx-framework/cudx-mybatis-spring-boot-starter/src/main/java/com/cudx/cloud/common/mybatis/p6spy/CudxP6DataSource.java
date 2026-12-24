package com.cudx.cloud.common.mybatis.p6spy;

import com.p6spy.engine.spy.P6DataSource;

import javax.sql.DataSource;

/**
 * 支持优雅关闭底层连接池的 P6Spy 数据源包装器。
 * <p>
 * 在保留 {@link P6DataSource} SQL 拦截能力的同时实现 {@link AutoCloseable}，确保容器关闭时正确释放 HikariCP 连接池。
 */
public class CudxP6DataSource extends P6DataSource implements AutoCloseable {

    private final DataSource delegate;

    /**
     * 构造 P6Spy 数据源包装器。
     *
     * @param delegate 原始底层数据源（如 HikariDataSource）
     */
    public CudxP6DataSource(DataSource delegate) {
        super(delegate);
        this.delegate = delegate;
    }

    /**
     * 关闭底层连接池资源。
     *
     * @throws Exception 关闭底层数据源失败时抛出
     */
    @Override
    public void close() throws Exception {
        if (delegate instanceof AutoCloseable closeable) {
            closeable.close();
        }
    }
}
