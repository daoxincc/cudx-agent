package com.cudx.cloud.job.scheduler;

import com.cudx.cloud.api.job.enums.JobHandleStatus;
import com.cudx.cloud.job.enums.JobTriggerStatus;
import com.cudx.cloud.api.notify.NoticeSender;
import com.cudx.cloud.api.notify.dto.NoticeSendCommand;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.job.entity.JobInfoEntity;
import com.cudx.cloud.job.entity.JobLogEntity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link JobAlarmService} 定时任务失败与超时站内信告警单元测试。
 */
@ExtendWith(MockitoExtension.class)
class JobAlarmServiceTest {

    @Mock
    private ObjectProvider<NoticeSender> noticeSenderProvider;

    @Mock
    private NoticeSender noticeSender;

    @Test
    void sendFailureAlarm_skipsWhenMissingInputsOrSender() {
        JobAlarmService service = new JobAlarmService(noticeSenderProvider);
        JobInfoEntity job = new JobInfoEntity();
        job.setId(UuidV7Util.nextId());
        job.setTenantId(TenantConstants.DEFAULT_TENANT);
        JobLogEntity logEntity = executionFor(job);

        service.sendFailureAlarm(null, logEntity, "err");
        service.sendFailureAlarm(job, null, "err");
        service.sendFailureAlarm(job, logEntity, "err");

        job.setAlarmUserIds("u1,u2");
        when(noticeSenderProvider.getIfAvailable()).thenReturn(null);
        service.sendFailureAlarm(job, logEntity, "err");

        job.setAlarmUserIds(" , , ");
        when(noticeSenderProvider.getIfAvailable()).thenReturn(noticeSender);
        service.sendFailureAlarm(job, logEntity, "err");

        verify(noticeSender, never()).send(any());
    }

    @Test
    void sendFailureAlarm_sendsDeduplicatedTimeoutNoticeAndTruncatesLongReason() {
        when(noticeSenderProvider.getIfAvailable()).thenReturn(noticeSender);
        JobAlarmService service = new JobAlarmService(noticeSenderProvider);

        UUID jobId = UUID.randomUUID();
        UUID logId = UUID.randomUUID();
        JobInfoEntity job = new JobInfoEntity();
        job.setId(jobId);
        job.setTenantId(TenantConstants.DEFAULT_TENANT);
        job.setJobCode("dailySync");
        job.setJobName("每日数据同步");
        job.setHandlerName("dailySyncHandler");
        job.setAlarmUserIds(" user-1 , user-2, user-1 ");

        JobLogEntity logEntity = executionFor(job);
        logEntity.setId(logId);
        logEntity.setHandleStatus(JobHandleStatus.TIMEOUT.name());
        logEntity.setTraceId("trace-123");

        String longReason = "X".repeat(299) + "😀尾部";
        service.sendFailureAlarm(job, logEntity, longReason);

        ArgumentCaptor<NoticeSendCommand> captor = ArgumentCaptor.forClass(NoticeSendCommand.class);
        verify(noticeSender).send(captor.capture());
        NoticeSendCommand cmd = captor.getValue();
        assertEquals(TenantConstants.DEFAULT_TENANT, cmd.tenantId());
        assertEquals("job-alarm:" + logId, cmd.bizEventId());
        assertEquals(List.of("user-1", "user-2"), cmd.recipientIds());
        assertTrue(cmd.title().contains("执行超时"));
        assertTrue(cmd.content().contains("HTTP / 处理器：dailySyncHandler"));
        assertTrue(cmd.content().endsWith("X".repeat(299) + "..."));
    }

    @Test
    void sendFailureAlarm_swallowsSenderExceptionGracefully() {
        when(noticeSenderProvider.getIfAvailable()).thenReturn(noticeSender);
        doThrow(new RuntimeException("notify down")).when(noticeSender).send(any());
        JobAlarmService service = new JobAlarmService(noticeSenderProvider);

        JobInfoEntity job = new JobInfoEntity();
        job.setId(UUID.randomUUID());
        job.setTenantId("tenant-a");
        job.setJobCode("cleanJob");
        job.setJobName("清理任务");
        job.setServiceName("cudx-job-service");
        job.setHandlerName("cleanHandler");
        job.setAlarmUserIds("admin-1");

        JobLogEntity logEntity = executionFor(job);
        logEntity.setId(UUID.randomUUID());
        logEntity.setHandleStatus(JobHandleStatus.FAILED.name());

        assertDoesNotThrow(() -> service.sendFailureAlarm(job, logEntity, null));
    }

    /** 待确认通知不能占用终态通知的幂等键。 */
    @Test
    void shouldSeparateUnknownDeliveryAndTimeout() {
        when(noticeSenderProvider.getIfAvailable()).thenReturn(noticeSender);
        JobAlarmService service = new JobAlarmService(noticeSenderProvider);
        JobInfoEntity job = new JobInfoEntity();
        job.setId(UUID.randomUUID());
        job.setTenantId(TenantConstants.DEFAULT_TENANT);
        job.setAlarmUserIds("user-1");
        job.setExecutorType("HTTP");
        job.setServiceName("staleService");
        job.setHandlerName("https://example.test/hook?key=private");
        JobLogEntity entry = executionFor(job);
        entry.setId(UUID.randomUUID());
        entry.setTriggerStatus(JobTriggerStatus.UNKNOWN.name());
        entry.setHandleStatus(JobHandleStatus.WAITING.name());
        service.sendFailureAlarm(job, entry, "投递待确认");
        entry.setHandleStatus(JobHandleStatus.TIMEOUT.name());
        service.sendFailureAlarm(job, entry, "超时");

        ArgumentCaptor<NoticeSendCommand> captor = ArgumentCaptor.forClass(NoticeSendCommand.class);
        verify(noticeSender, org.mockito.Mockito.times(2)).send(captor.capture());
        NoticeSendCommand pending = captor.getAllValues().getFirst();
        assertEquals("job-delivery-unknown:" + entry.getId(), pending.bizEventId());
        assertFalse(pending.content().contains("example.test"));
        assertFalse(pending.content().contains("staleService"));
        assertTrue(pending.title().contains("投递待确认"));
        assertEquals("job-alarm:" + entry.getId(), captor.getValue().bizEventId());
    }

    /** 合法的最长名称和编码组合不能导致通知标题超出存储上限。 */
    @Test
    void limitsAlarmTitleAndKeepsFullDetails() {
        when(noticeSenderProvider.getIfAvailable()).thenReturn(noticeSender);
        JobInfoEntity job = new JobInfoEntity();
        job.setId(UUID.randomUUID());
        job.setTenantId(TenantConstants.DEFAULT_TENANT);
        job.setJobName("😀".repeat(128));
        job.setJobCode("A".repeat(100));
        job.setAlarmUserIds("user-1");
        JobLogEntity entry = executionFor(job);
        entry.setId(UUID.randomUUID());
        new JobAlarmService(noticeSenderProvider).sendFailureAlarm(job, entry, "失败");

        ArgumentCaptor<NoticeSendCommand> captor = ArgumentCaptor.forClass(NoticeSendCommand.class);
        verify(noticeSender).send(captor.capture());
        NoticeSendCommand command = captor.getValue();
        assertTrue(command.title().codePointCount(0, command.title().length()) <= 200);
        assertTrue(command.title().contains(job.getJobName()));
        assertTrue(command.content().contains(job.getJobCode()));
    }

    /** 旧版本失败回调必须标明原任务，不能把新配置的服务和处理器写入通知。 */
    @Test
    void shouldDescribeExecutionSnapshotAfterJobEdit() {
        when(noticeSenderProvider.getIfAvailable()).thenReturn(noticeSender);
        JobInfoEntity job = new JobInfoEntity();
        job.setId(UUID.randomUUID());
        job.setTenantId(TenantConstants.DEFAULT_TENANT);
        job.setJobName("新版同步");
        job.setJobCode("newSync");
        job.setScheduleVersion(2);
        job.setServiceName("newService");
        job.setHandlerName("newHandler");
        job.setAlarmUserIds("user-1");

        JobLogEntity entry = executionFor(job);
        entry.setId(UUID.randomUUID());
        entry.setJobName("旧版同步");
        entry.setJobCode("oldSync");
        entry.setHandlerName("https://example.test/hook?key=private");
        entry.setScheduleVersion(1);
        entry.setHandleStatus(JobHandleStatus.FAILED.name());

        new JobAlarmService(noticeSenderProvider).sendFailureAlarm(job, entry, "失败");
        ArgumentCaptor<NoticeSendCommand> captor = ArgumentCaptor.forClass(NoticeSendCommand.class);
        verify(noticeSender).send(captor.capture());
        NoticeSendCommand command = captor.getValue();
        assertTrue(command.title().contains("旧版同步 (oldSync)"));
        assertTrue(command.content().contains("旧版同步（编码：oldSync）"));
        assertFalse(command.content().contains("newService"));
        assertFalse(command.content().contains("newHandler"));
        assertFalse(command.content().contains("example.test"));
    }

    /** 巡检告警同样必须核对租户和任务归属。 */
    @Test
    void rejectUnrelatedExecution() {
        var service = new JobAlarmService(noticeSenderProvider);
        var job = new JobInfoEntity();
        job.setId(UuidV7Util.nextId());
        job.setTenantId("tenant-a");
        job.setAlarmUserIds("user-1");
        var entry = executionFor(job);
        entry.setTenantId("tenant-b");
        service.sendFailureAlarm(job, entry, "执行失败");
        entry.setTenantId(job.getTenantId());
        entry.setJobId(UuidV7Util.nextId());
        service.sendFailureAlarm(job, entry, "执行失败");
        verify(noticeSenderProvider, never()).getIfAvailable();
    }

    /**
     * 构建具有完整归属信息的执行记录。
     *
     * @param job 任务定义
     * @return 同租户的关联记录
     */
    private JobLogEntity executionFor(JobInfoEntity job) {
        var entry = new JobLogEntity();
        entry.setJobId(job.getId());
        entry.setTenantId(job.getTenantId());
        return entry;
    }
}
