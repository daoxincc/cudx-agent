package com.cudx.cloud.job.job;

import com.cudx.cloud.api.job.annotation.CudxJob;
import com.cudx.cloud.api.job.model.JobContext;
import com.cudx.cloud.api.job.model.JobResult;
import com.cudx.cloud.job.service.JobLogService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 定时任务中心内置处理器：定期清理超过保留天数的历史执行日志。
 */
@Component
public class JobLogCleanHandler {

    private static final Logger log = LoggerFactory.getLogger(JobLogCleanHandler.class);

    private final JobLogService jobLogService;
    private final ObjectMapper objectMapper;

    /**
     * 构造执行日志清理处理器。
     *
     * @param jobLogService 执行日志服务
     * @param objectMapper  JSON 解析器
     */
    public JobLogCleanHandler(JobLogService jobLogService, ObjectMapper objectMapper) {
        this.jobLogService = jobLogService;
        this.objectMapper = objectMapper;
    }

    /**
     * 清理超过保留天数的定时任务执行日志（支持 JSON 参数 {@code {"retentionDays": 30}}）。
     *
     * @param context 任务执行上下文
     * @return 执行结果摘要
     */
    @CudxJob(value = JobLogService.CLEAN_HANDLER, description = "定期清理超过保留天数的定时任务历史执行日志")
    public JobResult cleanExpiredLogs(JobContext context) {
        int retentionDays = parseRetentionDays(context.getParam());
        context.log("开始清理 {} 天前的定时任务执行日志", retentionDays);
        int deleted = jobLogService.cleanForExecution(context.getLogId(), retentionDays);
        context.log("历史执行日志清理完成，共删除 {} 条记录", deleted);
        return JobResult.success("清理完成，共删除 " + deleted + " 条过期执行日志（保留最近 " + retentionDays + " 天）");
    }

    /**
     * 从清理任务 JSON 参数中解析日志保留天数，未配置或解析失败时默认保留 30 天。
     *
     * @param param 任务参数 JSON 字符串
     * @return 日志保留天数
     */
    private int parseRetentionDays(String param) {
        if (!StringUtils.hasText(param)) {
            return 30;
        }
        try {
            JsonNode node = objectMapper.readTree(param);
            JsonNode days = node == null ? null : node.get("retentionDays");
            // 禁止布尔值转为 1、小数截断及长整数溢出，同时兼容字符串形式的整数。
            if (days != null && (days.isIntegralNumber() || days.isString())) {
                int value = Integer.parseInt(days.asString().trim());
                if (value > 0) {
                    return value;
                }
            }
        } catch (Exception ex) {
            log.warn("解析日志清理任务参数失败，默认保留 30 天，异常类型：{}", ex.getClass().getSimpleName());
        }
        return 30;
    }
}
