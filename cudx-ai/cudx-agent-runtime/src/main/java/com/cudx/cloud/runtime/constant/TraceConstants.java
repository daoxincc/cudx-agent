package com.cudx.cloud.runtime.constant;

import java.util.Set;

/**
 * Agent 全链路可观测性（Trace Explorer）常量配置。
 */
public final class TraceConstants {

    /** 异步写入队列最大容量（超出时丢弃新 Span 并记录告警，避免拖垮主链路） */
    public static final int ASYNC_QUEUE_CAPACITY = 4096;

    /** 单次批量落库最大 Span 数量 */
    public static final int FLUSH_BATCH_SIZE = 64;

    /** 异步刷新最大等待间隔（毫秒） */
    public static final long FLUSH_INTERVAL_MS = 500L;

    /** 单个文本字段最大保留长度（超出自动截断） */
    public static final int MAX_TEXT_LENGTH = 8000;

    /** Run 列表输入/输出摘要最大保留长度 */
    public static final int MAX_PREVIEW_LENGTH = 500;

    /** 递归脱敏最大嵌套深度 */
    public static final int MAX_SANITIZE_DEPTH = 6;

    /** 默认分页每页大小 */
    public static final int DEFAULT_PAGE_SIZE = 20;

    /** 最大分页每页大小 */
    public static final int MAX_PAGE_SIZE = 100;

    /** 指标查询默认回溯小时数 */
    public static final int DEFAULT_METRICS_HOURS = 24;

    /** 超过该小时数自动按天聚合趋势，否则按小时聚合 */
    public static final int HOURLY_BUCKET_MAX_HOURS = 72;

    /** 需要自动脱敏的敏感字段关键词（小写匹配） */
    public static final Set<String> SENSITIVE_KEY_TOKENS = Set.of(
            "password", "passwd", "secret", "token", "apikey", "api_key",
            "authorization", "credential", "privatekey", "private_key", "accesskey", "access_key"
    );

    /** 脱敏替换掩码 */
    public static final String REDACTED_MASK = "***REDACTED***";

    /** 截断尾缀标记 */
    public static final String TRUNCATED_SUFFIX = "... [truncated]";

    /** 私有构造器，禁止外部实例化常量类。 */
    private TraceConstants() {
    }
}
