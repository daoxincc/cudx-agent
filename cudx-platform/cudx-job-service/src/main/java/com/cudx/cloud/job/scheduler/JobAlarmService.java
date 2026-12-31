package com.cudx.cloud.job.scheduler;

import com.cudx.cloud.api.job.enums.JobHandleStatus;
import com.cudx.cloud.api.job.model.JobLogText;
import com.cudx.cloud.job.enums.JobTriggerStatus;
import com.cudx.cloud.api.notify.NoticeSender;
import com.cudx.cloud.api.notify.dto.NoticeSendCommand;
import com.cudx.cloud.api.notify.enums.NoticeCategory;
import com.cudx.cloud.api.notify.enums.NoticeChannel;
import com.cudx.cloud.api.notify.enums.NoticeLevel;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.job.entity.JobInfoEntity;
import com.cudx.cloud.job.entity.JobLogEntity;
import com.cudx.cloud.job.enums.JobExecutorType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * 定时任务失败与超时站内信告警服务。
 * <p>
 * 复用 {@code cudx-notify-api} 的 {@link NoticeSender} 异步投递站内信，
 * 并通过 {@code bizEventId} 保证同一条执行日志不会重复发送告警。
 */
@Component
public class JobAlarmService {

    /** 通知中心标题上限，按 Unicode 码点计数。 */
    private static final int MAX_TITLE_LENGTH = 200;
    private static final Logger log = LoggerFactory.getLogger(JobAlarmService.class);

    private final ObjectProvider<NoticeSender> noticeSenderProvider;

    /**
     * 构造任务告警服务。
     *
     * @param noticeSenderProvider 通知发送器提供者
     */
    public JobAlarmService(ObjectProvider<NoticeSender> noticeSenderProvider) {
        this.noticeSenderProvider = noticeSenderProvider;
    }

    /**
     * 向任务配置的告警接收人发送失败或超时站内信告警。
     *
     * @param job      任务定义
     * @param jobLog   执行日志
     * @param reason   失败或超时说明
     */
    public void sendFailureAlarm(JobInfoEntity job, JobLogEntity jobLog, String reason) {
        if (job == null || jobLog == null || !StringUtils.hasText(job.getAlarmUserIds())) {
            return;
        }
        NoticeSender sender = noticeSenderProvider.getIfAvailable();
        if (sender == null) {
            return;
        }
        List<String> recipients = Arrays.stream(job.getAlarmUserIds().split(","))
                .map(String::trim)
                .filter(StringUtils::hasText)
                .distinct()
                .toList();
        if (recipients.isEmpty()) {
            return;
        }
        // 待确认后仍可能收到失败回调或发生超时，两类通知必须分别去重。
        boolean pending = JobTriggerStatus.UNKNOWN.name().equals(jobLog.getTriggerStatus())
                && JobHandleStatus.WAITING.name().equals(jobLog.getHandleStatus());
        String eventId = (pending ? "job-delivery-unknown:" : "job-alarm:") + jobLog.getId();
        String statusLabel = "执行失败";
        if (pending) {
            statusLabel = "投递待确认";
        } else if (JobHandleStatus.TIMEOUT.name().equalsIgnoreCase(jobLog.getHandleStatus())) {
            statusLabel = "执行超时";
        }
        String summary = String.format("【定时任务%s】%s", statusLabel, job.getJobName());
        String title = summary + " (" + job.getJobCode() + ")";
        // 名称与编码分别合法时，组合标题仍可能超长，正文保留完整编码。
        if (title.codePointCount(0, title.length()) > MAX_TITLE_LENGTH) {
            title = summary;
        }
        String briefReason = reason != null && reason.length() > 300 ? JobLogText.prefix(reason, 300) + "..." : reason;
        String content = String.format(
                "任务：%s（编码：%s）\n目标服务：%s / 处理器：%s\n执行状态：%s\nTraceId：%s\n详情：%s",
                job.getJobName(),
                job.getJobCode(),
                StringUtils.hasText(job.getServiceName()) ? job.getServiceName() : JobExecutorType.HTTP.name(),
                JobExecutorType.HTTP.name().equalsIgnoreCase(job.getExecutorType())
                        ? "HTTP 回调" : job.getHandlerName(),
                jobLog.getHandleStatus(),
                jobLog.getTraceId() != null ? jobLog.getTraceId() : "-",
                briefReason != null ? briefReason : "请前往执行日志查看完整信息"
        );
        try {
            sender.send(new NoticeSendCommand(
                    StringUtils.hasText(job.getTenantId()) ? job.getTenantId() : TenantConstants.DEFAULT_TENANT,
                    job.getOrgId(),
                    eventId,
                    NoticeCategory.AUDIT_ALERT,
                    NoticeLevel.WARNING,
                    NoticeChannel.INBOX,
                    title,
                    content,
                    recipients,
                    "JOB_LOG",
                    jobLog.getId().toString(),
                    "/jobs/logs",
                    null,
                    "定时任务中心",
                    Map.of("jobId", job.getId().toString(), "logId", jobLog.getId().toString())
            ));
        } catch (Exception ex) {
            log.warn("发送定时任务失败告警通知失败: logId={}, reason={}", jobLog.getId(), ex.getMessage());
        }
    }
}
