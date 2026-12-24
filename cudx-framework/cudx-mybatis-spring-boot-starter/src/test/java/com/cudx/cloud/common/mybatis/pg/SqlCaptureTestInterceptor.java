package com.cudx.cloud.common.mybatis.pg;

import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;

/**
 * 测试专用 MyBatis SQL 采集拦截器：记录当前线程实际下发至 PostgreSQL 的完整最终 SQL（含多租户与分页改写结果）。
 */
@Intercepts({
        @Signature(
                type = StatementHandler.class,
                method = "prepare",
                args = {Connection.class, Integer.class}
        )
})
public class SqlCaptureTestInterceptor implements Interceptor {

    private static final ThreadLocal<List<String>> CAPTURED = new ThreadLocal<>();

    /**
     * 开启当前线程的 SQL 捕获并清空历史记录。
     */
    public static void startCapture() {
        CAPTURED.set(new ArrayList<>());
    }

    /**
     * 获取当前线程已捕获的 SQL 快照列表。
     *
     * @return SQL 字符串列表
     */
    public static List<String> getCapturedSqls() {
        List<String> list = CAPTURED.get();
        return list == null ? List.of() : List.copyOf(list);
    }

    /**
     * 清理当前线程的 SQL 捕获上下文。
     */
    public static void clear() {
        CAPTURED.remove();
    }

    @Override
    public Object intercept(Invocation invocation) throws Throwable {
        List<String> bucket = CAPTURED.get();
        if (bucket != null && invocation.getTarget() instanceof StatementHandler handler) {
            String sql = handler.getBoundSql().getSql();
            if (sql != null) {
                bucket.add(sql.replaceAll("\\s+", " ").trim());
            }
        }
        return invocation.proceed();
    }
}
