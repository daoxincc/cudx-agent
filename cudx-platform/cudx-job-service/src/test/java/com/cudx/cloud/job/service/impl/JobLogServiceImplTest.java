package com.cudx.cloud.job.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.job.dto.JobCallbackRequest;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.api.job.enums.JobHandleStatus;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.job.dto.JobLogQuery;
import com.cudx.cloud.job.entity.JobInfoEntity;
import com.cudx.cloud.job.entity.JobLogEntity;
import com.cudx.cloud.job.mapper.JobInfoMapper;
import com.cudx.cloud.job.mapper.JobLogMapper;
import com.cudx.cloud.job.scheduler.JobAlarmService;
import com.cudx.cloud.job.scheduler.JobDispatcher;
import com.cudx.cloud.job.scheduler.JobSchedulerEngine;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link JobLogServiceImpl} 执行日志查询、异步回调与终止逻辑单元测试。
 */
@ExtendWith(MockitoExtension.class)
class JobLogServiceImplTest {

    @Mock
    private JobLogMapper jobLogMapper;

    @Mock
    private JobInfoMapper jobInfoMapper;

    @Mock
    private JobDispatcher dispatcher;

    @Mock
    private JobSchedulerEngine schedulerEngine;

    @Mock
    private JobAlarmService alarmService;

    private JobLogServiceImpl service;

    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), JobLogEntity.class);
    }

    @BeforeEach
    void setUp() {
        service = new JobLogServiceImpl(jobLogMapper, jobInfoMapper, dispatcher, schedulerEngine, alarmService);
        UUID defaultOrg = UUID.randomUUID();
        UserContextHolder.set(new UserContext(
                UUID.randomUUID().toString(), "admin", "default",
                Set.of("ADMIN"), Set.of("*"), true,
                defaultOrg.toString(), "ORG_ROOT", DataScopeType.ALL, Set.of(defaultOrg.toString())
        ));
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
    }

    @Test
    void page_clampsPaginationAndReturnsRecords() {
        JobLogEntity record = new JobLogEntity();
        record.setId(UUID.randomUUID());
        Page<JobLogEntity> pageResult = new Page<>(1, 100);
        pageResult.setRecords(List.of(record));
        pageResult.setTotal(1L);
        when(jobLogMapper.selectPage(any(), any(LambdaQueryWrapper.class))).thenReturn(pageResult);

        JobLogQuery query = new JobLogQuery();
        query.setPage(0);
        query.setSize(500);
        query.setJobId(UUID.randomUUID());
        query.setJobCode(" sync ");
        query.setTriggerType("CRON");
        query.setHandleStatus("SUCCESS");

        PageResult<JobLogEntity> res = service.page(query);
        assertEquals(1L, res.total());
        assertEquals(1L, res.pageNum());
        assertEquals(100L, res.pageSize());
        assertEquals(1, res.records().size());
    }

    @Test
    void getById_throwsNotFoundWhenMissing() {
        UUID id = UUID.randomUUID();
        when(jobLogMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);
        assertThrows(BusinessException.class, () -> service.getById(id));
    }

    @Test
    void handleCallback_ignoresStaleRunningCallbackOnTerminalLog() {
        UUID logId = UUID.randomUUID();
        JobLogEntity terminalLog = new JobLogEntity();
        terminalLog.setId(logId);
        terminalLog.setHandleStatus(JobHandleStatus.SUCCESS.name());
        when(jobLogMapper.selectById(logId)).thenReturn(terminalLog);

        service.handleCallback(null);
        service.handleCallback(new JobCallbackRequest(logId, JobHandleStatus.RUNNING, "late", null, null, null));

        verify(jobLogMapper, never()).update(any(LambdaUpdateWrapper.class));
    }

    /** 日志与任务版本相同也不能跨租户创建重试计划。 */
    @Test
    void mismatchedTenantPreventsRetry() {
        var job = new JobInfoEntity();
        job.setId(UuidV7Util.nextId());
        job.setTenantId("tenant-a");
        job.setScheduleVersion(1);
        job.setRetryCount(1);
        var entry = new JobLogEntity();
        entry.setId(UuidV7Util.nextId());
        entry.setJobId(job.getId());
        entry.setTenantId("tenant-b");
        entry.setScheduleVersion(1);
        entry.setHandleStatus(JobHandleStatus.RUNNING.name());
        when(jobLogMapper.selectById(entry.getId())).thenReturn(entry);
        when(jobLogMapper.update(any(LambdaUpdateWrapper.class))).thenReturn(1);
        when(jobInfoMapper.selectById(job.getId())).thenReturn(job);
        service.handleCallback(new JobCallbackRequest(entry.getId(), JobHandleStatus.FAILED,
                "执行失败", null, OffsetDateTime.now(), null));
        org.mockito.Mockito.verifyNoInteractions(schedulerEngine, alarmService);
    }

    @Test
    void handleCallback_schedulesRetryWhenFailedAndAttemptsRemain() {
        UUID logId = UUID.randomUUID();
        UUID jobId = UUID.randomUUID();
        JobLogEntity logEntity = new JobLogEntity();
        logEntity.setId(logId);
        logEntity.setJobId(jobId);
        logEntity.setHandleStatus(JobHandleStatus.RUNNING.name());
        logEntity.setRetryAttempt(1);
        logEntity.setJobParam("{\"k\":\"v\"}");

        JobInfoEntity job = new JobInfoEntity();
        job.setId(jobId);
        job.setTenantId("tenant-a");
        logEntity.setTenantId(job.getTenantId());
        job.setRetryCount(3);
        job.setScheduleVersion(1);
        logEntity.setScheduleVersion(1);

        when(jobLogMapper.selectById(logId)).thenReturn(logEntity);
        when(jobLogMapper.update(any(LambdaUpdateWrapper.class))).thenReturn(1);
        when(jobInfoMapper.selectById(jobId)).thenReturn(job);

        OffsetDateTime now = OffsetDateTime.now();
        service.handleCallback(new JobCallbackRequest(
                logId, JobHandleStatus.FAILED, "boom", now.minusSeconds(2), now, 2000L));

        verify(jobLogMapper).update(any(LambdaUpdateWrapper.class));
        verify(schedulerEngine).scheduleRetry(job, 10L, logEntity);
        verify(alarmService, never()).sendFailureAlarm(any(), any(), any());
    }

    @Test
    void handleCallback_sendsAlarmWhenRetriesExhausted() {
        UUID logId = UUID.randomUUID();
        UUID jobId = UUID.randomUUID();
        JobLogEntity logEntity = new JobLogEntity();
        logEntity.setId(logId);
        logEntity.setJobId(jobId);
        logEntity.setHandleStatus(JobHandleStatus.RUNNING.name());
        logEntity.setRetryAttempt(2);

        JobInfoEntity job = new JobInfoEntity();
        job.setId(jobId);
        job.setTenantId("tenant-a");
        logEntity.setTenantId(job.getTenantId());
        job.setRetryCount(2);

        when(jobLogMapper.selectById(logId)).thenReturn(logEntity);
        when(jobLogMapper.update(any(LambdaUpdateWrapper.class))).thenReturn(1);
        when(jobInfoMapper.selectById(jobId)).thenReturn(job);

        service.handleCallback(new JobCallbackRequest(
                logId, JobHandleStatus.TIMEOUT, "timeout", null, OffsetDateTime.now(), 5000L));

        verify(schedulerEngine, never()).scheduleRetry(any(), any(Long.class), any());
        verify(alarmService).sendFailureAlarm(job, logEntity, "timeout");
    }

    @Test
    void kill_returnsFalseForTerminalAndUpdatesRunningLog() {
        UUID terminalId = UUID.randomUUID();
        JobLogEntity done = new JobLogEntity();
        done.setId(terminalId);
        done.setHandleStatus(JobHandleStatus.SUCCESS.name());
        when(jobLogMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(done);
        assertFalse(service.kill(terminalId));

        UUID runningId = UUID.randomUUID();
        JobLogEntity running = new JobLogEntity();
        running.setId(runningId);
        running.setHandlerName("demo");
        running.setHandleStatus(JobHandleStatus.RUNNING.name());
        running.setTriggerTime(OffsetDateTime.now().minusSeconds(3));
        // 权限检查后派发线程完成故障转移，终止操作应使用更新成功时的执行器地址。
        running.setExecutorAddress("http://127.0.0.1:8080");
        JobLogEntity latest = new JobLogEntity();
        latest.setId(runningId);
        latest.setHandlerName("demo");
        latest.setHandleStatus(JobHandleStatus.KILLED.name());
        latest.setExecutorAddress("http://127.0.0.1:8081");
        when(jobLogMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(running, latest);
        when(jobLogMapper.update(any(LambdaUpdateWrapper.class))).thenReturn(1);
        when(dispatcher.killRemote(latest)).thenReturn(true);

        assertTrue(service.kill(runningId));
        verify(jobLogMapper, org.mockito.Mockito.times(2)).update(any(LambdaUpdateWrapper.class));
    }

    @Test
    void cleanBeforeDays_enforcesMinimumOneDayRetention() {
        when(jobLogMapper.delete(any(LambdaQueryWrapper.class))).thenReturn(12);

        int deleted = service.cleanBeforeDays(0);

        assertEquals(12, deleted);
        ArgumentCaptor<LambdaQueryWrapper> captor = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(jobLogMapper).delete(captor.capture());
        LambdaQueryWrapper<JobLogEntity> query = captor.getValue();
        assertTrue(query.getSqlSegment().contains("tenant_id"));
        assertTrue(query.getParamNameValuePairs().values().stream()
                .anyMatch(value -> value instanceof OffsetDateTime cutoff
                        && cutoff.isBefore(OffsetDateTime.now().minusHours(23))
                        && cutoff.isAfter(OffsetDateTime.now().minusHours(25))));
    }

    @Test
    void ignoresLateFailureAfterSuccess() {
        JobLogEntity log = new JobLogEntity();
        log.setId(UUID.randomUUID());
        log.setHandleStatus(JobHandleStatus.SUCCESS.name());
        when(jobLogMapper.selectById(log.getId())).thenReturn(log);
        service.handleCallback(new JobCallbackRequest(log.getId(), JobHandleStatus.FAILED, "重复回调", null, null, null));
        verify(jobLogMapper, never()).update(any(LambdaUpdateWrapper.class));
    }

    @Test
    void lostCallbackRaceDoesNotStartFailureProcessing() {
        JobLogEntity log = new JobLogEntity();
        log.setId(UUID.randomUUID());
        log.setJobId(UUID.randomUUID());
        log.setHandleStatus(JobHandleStatus.RUNNING.name());
        when(jobLogMapper.selectById(log.getId())).thenReturn(log);
        // 模拟超时巡检已抢先提交，条件更新影响零行。
        service.handleCallback(new JobCallbackRequest(log.getId(), JobHandleStatus.FAILED, "晚到", null, null, null));
        verify(jobInfoMapper, never()).selectById(log.getJobId());
    }

    @Test
    void killDoesNotContactExecutorWhenAnotherWriterAlreadyFinished() {
        JobLogEntity running = new JobLogEntity();
        running.setId(UUID.randomUUID());
        running.setHandleStatus(JobHandleStatus.RUNNING.name());
        running.setHandlerName("demo");
        running.setExecutorAddress("http://127.0.0.1:8080");
        when(jobLogMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(running);
        assertFalse(service.kill(running.getId()));
        verify(dispatcher, never()).killRemote(any());
    }
}
