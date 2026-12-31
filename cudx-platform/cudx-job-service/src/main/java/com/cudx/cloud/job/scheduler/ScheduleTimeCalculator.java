package com.cudx.cloud.job.scheduler;

import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.job.enums.JobErrorCode;
import com.cudx.cloud.job.enums.JobScheduleType;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 定时任务触发时间计算器（统一基于 {@code Asia/Shanghai} 东八区）。
 */
@Component
public class ScheduleTimeCalculator {

    /** 数据库时间戳的最后一个可存储微秒，按绝对时间比较以处理跨年偏移。 */
    private static final OffsetDateTime MAX_TIMESTAMP = OffsetDateTime.parse("+294276-12-31T23:59:59.999999Z");

    private static final ZoneId SHANGHAI_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter LOCAL_DT_FMT = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")
            .withResolverStyle(ResolverStyle.STRICT);

    /**
     * 校验调度类型与表达式合法性。
     *
     * @param scheduleType 调度类型（CRON / FIX_RATE / ONCE）
     * @param scheduleConf 调度配置
     */
    public void validate(String scheduleType, String scheduleConf) {
        if (!StringUtils.hasText(scheduleConf)) {
            // 调度配置不能为空
            throw BusinessException.of(JobErrorCode.SCHEDULE_CONF_REQUIRED);
        }
        JobScheduleType type = parseType(scheduleType);
        switch (type) {
            case CRON -> {
                try {
                    CronExpression.parse(scheduleConf.trim());
                } catch (IllegalArgumentException ex) {
                    // Cron 表达式格式无效：{0}
                    throw BusinessException.of(JobErrorCode.CRON_EXPRESSION_INVALID, ex.getMessage());
                }
            }
            case FIX_RATE -> nextFixedTime(scheduleConf, OffsetDateTime.now(SHANGHAI_ZONE));
            case ONCE -> parseOnceTime(scheduleConf.trim());
        }
    }

    /**
     * 计算给定基准时间之后的下一次触发时间。
     *
     * @param scheduleType 调度类型
     * @param scheduleConf 调度配置
     * @param baseTime     基准时间
     * @return 下一次触发时间；若一次性任务已过或不再触发则返回 {@code null}
     */
    public OffsetDateTime computeNext(String scheduleType, String scheduleConf, OffsetDateTime baseTime) {
        OffsetDateTime from = baseTime != null ? baseTime : OffsetDateTime.now(SHANGHAI_ZONE);
        JobScheduleType type = parseType(scheduleType);
        return switch (type) {
            case CRON -> {
                CronExpression expr = CronExpression.parse(scheduleConf.trim());
                ZonedDateTime next = expr.next(from.atZoneSameInstant(SHANGHAI_ZONE));
                yield next != null ? next.toOffsetDateTime() : null;
            }
            case FIX_RATE -> nextFixedTime(scheduleConf, from);
            case ONCE -> {
                OffsetDateTime target = parseOnceTime(scheduleConf.trim());
                yield target.isAfter(from) ? target : null;
            }
        };
    }

    /**
     * 预览未来 {@code count} 次触发时间（供前端 Cron 编辑器实时预览）。
     *
     * @param scheduleType 调度类型
     * @param scheduleConf 调度配置
     * @param count        预览条数（1~20）
     * @return 触发时间列表
     */
    public List<OffsetDateTime> previewNextTimes(String scheduleType, String scheduleConf, int count) {
        validate(scheduleType, scheduleConf);
        int limit = Math.max(1, Math.min(count, 20));
        List<OffsetDateTime> result = new ArrayList<>(limit);
        OffsetDateTime cursor = OffsetDateTime.now(SHANGHAI_ZONE);
        for (int i = 0; i < limit; i++) {
            OffsetDateTime next = computeNext(scheduleType, scheduleConf, cursor);
            if (next == null) {
                break;
            }
            result.add(next);
            cursor = next;
        }
        return result;
    }

    /**
     * 解析调度类型字符串，为空时默认为 CRON，不支持时抛出业务异常。
     *
     * @param raw 原始调度类型字符串
     * @return 调度类型枚举
     */
    private JobScheduleType parseType(String raw) {
        if (!StringUtils.hasText(raw)) {
            return JobScheduleType.CRON;
        }
        try {
            return JobScheduleType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            // 不支持的调度类型：{0}
            throw BusinessException.of(JobErrorCode.SCHEDULE_TYPE_UNSUPPORTED, raw);
        }
    }

    /**
     * 解析一次性调度目标时间，依次兼容 ISO-8601 带偏移格式与东八区本地时间格式。
     *
     * @param raw 原始时间字符串
     * @return 解析后的带偏移时间戳
     */
    private OffsetDateTime parseOnceTime(String raw) {
        try {
            OffsetDateTime target = raw.contains(" ")
                    ? LocalDateTime.parse(raw, LOCAL_DT_FMT).atZone(SHANGHAI_ZONE).toOffsetDateTime()
                    : OffsetDateTime.parse(raw);
            if (target.isAfter(MAX_TIMESTAMP)) {
                // 一次性任务时间格式无效
                throw BusinessException.of(JobErrorCode.ONCE_TIME_INVALID);
            }
            return target;
        } catch (DateTimeException ex) {
            // 一次性任务时间格式无效
            throw BusinessException.of(JobErrorCode.ONCE_TIME_INVALID);
        }
    }

    /**
     * 使用长整型解析间隔，在校验及实际计算时统一检查时间戳范围。
     *
     * @param raw 秒数配置
     * @param from 调度基准
     * @return 下一次触发时间
     */
    private OffsetDateTime nextFixedTime(String raw, OffsetDateTime from) {
        try {
            long seconds = Long.parseLong(raw.trim());
            if (seconds < 1) {
                // 固定频率间隔必须大于等于 1 秒
                throw BusinessException.of(JobErrorCode.FIX_RATE_MIN_INTERVAL);
            }
            OffsetDateTime next = from.plusSeconds(seconds);
            if (next.isAfter(MAX_TIMESTAMP)) {
                // 固定频率间隔超出可用范围
                throw BusinessException.of(JobErrorCode.FIX_RATE_INVALID_INTEGER);
            }
            return next;
        } catch (NumberFormatException | DateTimeException | ArithmeticException ex) {
            // 固定频率间隔必须为有效正整数（秒）
            throw BusinessException.of(JobErrorCode.FIX_RATE_INVALID_INTEGER);
        }
    }
}
