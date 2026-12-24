package com.cudx.cloud.common.mybatis.p6spy;

import com.p6spy.engine.spy.appender.MessageFormattingStrategy;

/**
 * CUDX 自定义 P6Spy SQL 日志格式化器。
 * <p>
 * 将参数已替换的可执行完整 SQL 压缩为单行并附带耗时，经由 SLF4J/Logback 输出以保留服务名与 {@code [TID:...]} 链路标识。
 */
public class CudxP6SpyLogFormat implements MessageFormattingStrategy {

    /**
     * 格式化单条 SQL 执行日志。
     *
     * @param connectionId 数据库连接标识
     * @param now          当前时间字符串
     * @param elapsed      执行耗时（毫秒）
     * @param category     事件分类（statement/batch 等）
     * @param prepared     预编译 SQL 模板
     * @param sql          参数替换后的完整可执行 SQL
     * @param url          数据库连接地址
     * @return 格式化后的日志文本；空白语句返回空串以跳过输出
     */
    @Override
    public String formatMessage(int connectionId, String now, long elapsed, String category,
                                String prepared, String sql, String url) {
        if (sql == null || sql.isBlank()) {
            return "";
        }
        String compactSql = sql.replaceAll("\\s+", " ").trim();
        return "Execute SQL (" + elapsed + "ms): " + compactSql;
    }
}
