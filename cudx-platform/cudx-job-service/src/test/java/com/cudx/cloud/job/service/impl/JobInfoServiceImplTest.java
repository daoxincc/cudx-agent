package com.cudx.cloud.job.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.job.enums.JobTriggerType;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.job.constant.JobStatusConstants;
import com.cudx.cloud.job.dto.ExecutorServiceVO;
import com.cudx.cloud.job.dto.JobInfoQuery;
import com.cudx.cloud.job.dto.JobInfoSaveRequest;
import com.cudx.cloud.job.entity.JobInfoEntity;
import com.cudx.cloud.job.enums.JobErrorCode;
import org.springframework.dao.DuplicateKeyException;
import com.cudx.cloud.job.mapper.JobInfoMapper;
import com.cudx.cloud.job.scheduler.JobDispatcher;
import com.cudx.cloud.job.scheduler.JobSchedulerEngine;
import com.cudx.cloud.job.scheduler.ScheduleTimeCalculator;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link JobInfoServiceImpl} 定时任务 CRUD、启停与手动触发单元测试。
 */
@ExtendWith(MockitoExtension.class)
class JobInfoServiceImplTest {

    @Mock
    private JobInfoMapper jobInfoMapper;

    @Mock
    private JobDispatcher dispatcher;

    @Mock
    private JobSchedulerEngine schedulerEngine;

    private final ScheduleTimeCalculator timeCalculator = new ScheduleTimeCalculator();

    private JobInfoServiceImpl service;

    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), JobInfoEntity.class);
    }

    @BeforeEach
    void setUp() {
        service = new JobInfoServiceImpl(jobInfoMapper, timeCalculator, dispatcher, schedulerEngine);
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
    void page_returnsPagedJobDefinitions() {
        JobInfoEntity entity = new JobInfoEntity();
        entity.setId(UUID.randomUUID());
        Page<JobInfoEntity> page = new Page<>(1, 20);
        page.setRecords(List.of(entity));
        page.setTotal(1L);
        when(jobInfoMapper.selectPage(any(), any(LambdaQueryWrapper.class))).thenReturn(page);

        JobInfoQuery query = new JobInfoQuery();
        query.setJobGroup("platform");
        query.setServiceName("cudx-job-service");
        query.setStatus(JobStatusConstants.STATUS_RUNNING);
        query.setKeyword(" clean ");

        PageResult<JobInfoEntity> res = service.page(query);
        assertEquals(1L, res.total());
        assertEquals(1, res.records().size());
    }

    @Test
    void create_validatesRequestAndWakesSchedulerWhenRunning() {
        UUID userId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        UserContextHolder.set(new UserContext(
                userId.toString(), "alice", "tenant-1",
                Set.of("ADMIN"), Set.of("job:info:create"), true,
                orgId.toString(), "ORG_ROOT", DataScopeType.ALL, Set.of(orgId.toString())
        ));
        when(jobInfoMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(0L);

        JobInfoSaveRequest req = validBeanRequest("job-01", JobStatusConstants.STATUS_RUNNING);
        JobInfoEntity created = service.create(req);

        assertNotNull(created.getId());
        assertEquals("tenant-1", created.getTenantId());
        // createdBy/updatedBy/createdAt/updatedAt 交由 MyBatis-Plus CudxAuditMetaObjectHandler 自动填充
        assertNull(created.getCreatedBy());
        assertEquals(userId, created.getOwnerUserId());
        assertEquals(orgId, created.getOrgId());
        assertEquals(JobStatusConstants.STATUS_RUNNING, created.getStatus());
        assertNotNull(created.getNextTriggerTime());
        verify(jobInfoMapper).insert(created);
        verify(schedulerEngine).wakeUp();
    }

    @Test
    void create_rejectsDuplicateCodeAndInvalidExecutorModes() {
        assertThrows(BusinessException.class, () -> service.create(null));

        JobInfoSaveRequest missingService = validBeanRequest("job-02", JobStatusConstants.STATUS_STOPPED);
        missingService.setServiceName(" ");
        assertThrows(BusinessException.class, () -> service.create(missingService));

        JobInfoSaveRequest badHttp = validBeanRequest("job-03", JobStatusConstants.STATUS_STOPPED);
        badHttp.setExecutorType("HTTP");
        for (String target : List.of("ftp://invalid.local/hook", "https://", "http:///path",
                "http://host:99999", "http://host:0", "http://host/%xx", "http://host/" + "a".repeat(244))) {
            badHttp.setHandlerName(target);
            assertThrows(BusinessException.class, () -> service.create(badHttp), target);
        }

        when(jobInfoMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(1L);
        assertThrows(BusinessException.class, () -> service.create(validBeanRequest("dup-code", 0)));
    }

    @Test
    void update_checksCodeConflictAndClearsNextTriggerWhenStopped() {
        UUID id = UUID.randomUUID();
        JobInfoEntity existing = new JobInfoEntity();
        existing.setId(id);
        existing.setTenantId("default");
        existing.setJobCode("old-code");
        existing.setStatus(JobStatusConstants.STATUS_RUNNING);
        when(jobInfoMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(existing);
        when(jobInfoMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(0L);

        JobInfoSaveRequest req = validBeanRequest("new-code", JobStatusConstants.STATUS_STOPPED);
        JobInfoEntity updated = service.update(id, req);

        assertEquals("new-code", updated.getJobCode());
        assertEquals(JobStatusConstants.STATUS_STOPPED, updated.getStatus());
        assertNull(updated.getNextTriggerTime());
        assertEquals(1, updated.getScheduleVersion());
        verify(jobInfoMapper).update(any(LambdaUpdateWrapper.class));
        verify(schedulerEngine, never()).wakeUp();
    }

    @Test
    void update_rejectsOccupiedJobCode() {
        UUID id = UUID.randomUUID();
        JobInfoEntity existing = new JobInfoEntity();
        existing.setId(id);
        existing.setTenantId("default");
        existing.setJobCode("old-code");
        when(jobInfoMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(existing);
        when(jobInfoMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(1L);

        assertThrows(BusinessException.class, () -> service.update(id, validBeanRequest("taken-code", 1)));
    }

    @Test
    void startStopDeleteAndUtilityMethodsWorkAsExpected() {
        UUID id = UUID.randomUUID();
        JobInfoEntity job = new JobInfoEntity();
        job.setId(id);
        job.setScheduleType("FIX_RATE");
        job.setScheduleConf("30");
        job.setStatus(JobStatusConstants.STATUS_STOPPED);
        when(jobInfoMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(job);

        JobInfoEntity started = service.start(id);
        assertEquals(JobStatusConstants.STATUS_RUNNING, started.getStatus());
        assertNotNull(started.getNextTriggerTime());
        verify(schedulerEngine).wakeUp();

        JobInfoEntity stopped = service.stop(id);
        assertEquals(JobStatusConstants.STATUS_STOPPED, stopped.getStatus());
        assertNull(stopped.getNextTriggerTime());

        // 过期一次性任务无法启动
        job.setScheduleType("ONCE");
        job.setScheduleConf("2020-01-01 00:00:00");
        assertThrows(BusinessException.class, () -> service.start(id));

        // 手动触发
        UUID logId = UUID.randomUUID();
        when(dispatcher.dispatch(any(JobDispatcher.DispatchCommand.class))).thenReturn(logId);
        assertThrows(BusinessException.class, () -> service.triggerOnce(id, "a\0b"));
        assertEquals(logId, service.triggerOnce(id, "{\"force\":true}"));
        ArgumentCaptor<JobDispatcher.DispatchCommand> captor = ArgumentCaptor.forClass(JobDispatcher.DispatchCommand.class);
        verify(dispatcher).dispatch(captor.capture());
        assertEquals(JobTriggerType.MANUAL, captor.getValue().triggerType());
        assertEquals("{\"force\":true}", captor.getValue().overrideParam());

        // 预览与执行器发现
        List<OffsetDateTime> preview = service.previewNextTimes("FIX_RATE", "10", 3);
        assertEquals(3, preview.size());
        ExecutorServiceVO vo = new ExecutorServiceVO("cudx-job-service", 1, List.of("127.0.0.1:8085"), List.of());
        when(dispatcher.discoverExecutors()).thenReturn(List.of(vo));
        assertEquals(1, service.listExecutors().size());

        // 删除
        service.delete(id);
        verify(jobInfoMapper).deleteById(id);

        // 跨组织越权访问/启停任务被拒绝
        UUID orgA = UUID.randomUUID();
        UUID orgB = UUID.randomUUID();
        job.setOrgId(orgB);
        job.setCreatedBy("other");
        UserContextHolder.set(new UserContext(
                UUID.randomUUID().toString(), "dept_user", "default",
                Set.of("USER"), Set.of("job:info:manage"), false,
                orgA.toString(), "ORG_A", DataScopeType.ORG, Set.of(orgA.toString())
        ));
        BusinessException denied = assertThrows(BusinessException.class, () -> service.getById(id));
        assertEquals(403, denied.getCode());
    }

    private JobInfoSaveRequest validBeanRequest(String code, int status) {
        JobInfoSaveRequest req = new JobInfoSaveRequest();
        req.setJobCode(code);
        req.setJobName("测试任务-" + code);
        req.setExecutorType("BEAN");
        req.setServiceName("cudx-job-service");
        req.setHandlerName("demoHandler");
        req.setScheduleType("FIX_RATE");
        req.setScheduleConf("60");
        req.setStatus(status);
        req.setTimeoutSeconds(30);
        req.setRetryCount(2);
        return req;
    }

    @Test
    void runningJobRequiresFutureTimeOnCreation() {
        JobInfoSaveRequest request = validBeanRequest("expired", JobStatusConstants.STATUS_RUNNING);
        request.setScheduleType("ONCE");
        request.setScheduleConf("2000-01-01 00:00:00");
        assertThrows(BusinessException.class, () -> service.create(request));
        verify(schedulerEngine, never()).wakeUp();
    }

    /** 重复启动不能推迟已有计划或让已预读的执行失效。 */
    @Test
    void repeatedStartPreservesExistingPlan() {
        UUID id = UUID.randomUUID();
        JobInfoEntity job = new JobInfoEntity();
        job.setId(id);
        job.setScheduleType("FIX_RATE");
        job.setScheduleConf("3600");
        job.setStatus(JobStatusConstants.STATUS_RUNNING);
        job.setScheduleVersion(7);
        OffsetDateTime due = OffsetDateTime.now().plusSeconds(2);
        job.setNextTriggerTime(due);
        when(jobInfoMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(job);

        JobInfoEntity result = service.start(id);
        assertEquals(due, result.getNextTriggerTime());
        assertEquals(7, result.getScheduleVersion());
        verify(jobInfoMapper, org.mockito.Mockito.never()).update(any(LambdaUpdateWrapper.class));
    }

    /** 未知策略不能静默切换为其他执行方式，非法状态也不能导致任务停用。 */
    @Test
    void rejectsUnsupportedExecutionSettingsBeforeSaving() {
        var executor = validBeanRequest("executor", JobStatusConstants.STATUS_RUNNING);
        executor.setExecutorType("OTHER");
        var route = validBeanRequest("route", JobStatusConstants.STATUS_RUNNING);
        route.setRouteStrategy("OTHER");
        var block = validBeanRequest("block", JobStatusConstants.STATUS_RUNNING);
        block.setBlockStrategy("OTHER");
        var misfire = validBeanRequest("misfire", JobStatusConstants.STATUS_RUNNING);
        misfire.setMisfireStrategy("OTHER");
        var status = validBeanRequest("status", -1);
        for (var request : List.of(executor, route, block, misfire, status)) {
            assertEquals(400, assertThrows(BusinessException.class, () -> service.create(request)).getCode());
        }
        verify(jobInfoMapper, never()).insert(any(JobInfoEntity.class));
    }

    /** 兼容大小写、首尾空格及可选策略缺省值。 */
    @Test
    void normalizesSupportedExecutionSettings() {
        var request = validBeanRequest("normalized", JobStatusConstants.STATUS_STOPPED);
        request.setExecutorType(" bean ");
        request.setRouteStrategy(" first ");
        request.setBlockStrategy(" serial ");
        request.setMisfireStrategy(" ");
        var saved = service.create(request);
        assertEquals("BEAN", saved.getExecutorType());
        assertEquals("FIRST", saved.getRouteStrategy());
        assertEquals("SERIAL", saved.getBlockStrategy());
        assertEquals("IGNORE", saved.getMisfireStrategy());
    }

    /** 接口与任务表单使用一致的超时和重试边界。 */
    @Test
    void shouldRejectOutOfRangeExecutionSettings() {
        JobInfoSaveRequest request = validBeanRequest("invalid-limits", JobStatusConstants.STATUS_STOPPED);
        for (int seconds : List.of(-1, 0, 4, 86401)) {
            request.setTimeoutSeconds(seconds);
            assertThrows(BusinessException.class, () -> service.create(request));
        }
        request.setTimeoutSeconds(5);
        for (int retries : List.of(-1, 11)) {
            request.setRetryCount(retries);
            assertThrows(BusinessException.class, () -> service.create(request));
        }
        request.setRetryCount(0);
        assertEquals(5, service.create(request).getTimeoutSeconds());
        request.setTimeoutSeconds(86400);
        request.setRetryCount(10);
        assertEquals(10, service.create(request).getRetryCount());
        request.setTimeoutSeconds(null);
        request.setRetryCount(null);
        JobInfoEntity defaults = service.create(request);
        assertEquals(60, defaults.getTimeoutSeconds());
        assertEquals(0, defaults.getRetryCount());
    }

    /** 限制持久化字段，补充字符按单个字符计数。 */
    @Test
    void validatesPersistedTextBeforeSaving() {
        JobInfoSaveRequest request = validBeanRequest("a".repeat(101), JobStatusConstants.STATUS_STOPPED);
        assertThrows(BusinessException.class, () -> service.create(request));
        request.setJobCode("job");
        request.setJobName("😀".repeat(128));
        assertEquals(request.getJobName(), service.create(request).getJobName());
        request.setJobName("😀".repeat(129));
        assertThrows(BusinessException.class, () -> service.create(request));
        request.setJobName("job");
        request.setRemark("a".repeat(501));
        assertThrows(BusinessException.class, () -> service.create(request));
        request.setRemark("");
        request.setJobParam("a\0b");
        assertThrows(BusinessException.class, () -> service.create(request));
    }

    /** 预检查通过后，并发写入占用相同编码也应得到既有业务错误。 */
    @Test
    void translatesConcurrentCodeConflicts() {
        JobInfoSaveRequest request = validBeanRequest("race", JobStatusConstants.STATUS_RUNNING);
        DuplicateKeyException conflict = new DuplicateKeyException("duplicate key", new java.sql.SQLException("unique constraint \"uk_job_info_code\""));
        when(jobInfoMapper.insert(any(JobInfoEntity.class))).thenThrow(conflict);
        BusinessException createError = assertThrows(BusinessException.class, () -> service.create(request));
        assertEquals(JobErrorCode.JOB_CODE_ALREADY_EXISTS.messageCode(), createError.getMessageCode());

        JobInfoEntity existing = new JobInfoEntity();
        existing.setId(UUID.randomUUID());
        existing.setTenantId("default");
        existing.setJobCode("before");
        when(jobInfoMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(existing);
        when(jobInfoMapper.update(any(LambdaUpdateWrapper.class))).thenThrow(conflict);
        BusinessException editError = assertThrows(BusinessException.class, () -> service.update(existing.getId(), request));
        assertEquals(JobErrorCode.JOB_CODE_OCCUPIED.messageCode(), editError.getMessageCode());
        verify(schedulerEngine, never()).wakeUp();
    }

    /** 主键冲突不得误报为编码占用。 */
    @Test
    void preservesOtherUniqueConflicts() {
        when(jobInfoMapper.insert(any(JobInfoEntity.class))).thenThrow(new DuplicateKeyException("job_info_pkey"));
        assertThrows(DuplicateKeyException.class,
                () -> service.create(validBeanRequest("race", JobStatusConstants.STATUS_STOPPED)));
    }

    /** 服务层直接调用也应拒绝缺少必填字段的任务定义。 */
    @Test
    void rejectsMissingFieldsBeforePersistence() {
        JobInfoSaveRequest request = validBeanRequest(null, JobStatusConstants.STATUS_STOPPED);
        assertThrows(BusinessException.class, () -> service.create(request));
        request.setJobCode("missing");
        request.setJobName("  ");
        assertThrows(BusinessException.class, () -> service.create(request));
        request.setJobName("任务");
        request.setHandlerName(null);
        assertThrows(BusinessException.class, () -> service.create(request));
        verify(jobInfoMapper, never()).insert(any(JobInfoEntity.class));
    }

    /** 校验保存时的清理权限，同时覆盖处理器名称带有首尾空白的情况。 */
    @Test
    void requiresTenantCleanupPermissionOnSave() {
        JobInfoSaveRequest request = validBeanRequest("clean", JobStatusConstants.STATUS_RUNNING);
        request.setHandlerName(" jobLogCleanJob ");
        assertThrows(BusinessException.class, () -> service.create(request));
        assertThrows(BusinessException.class, () -> service.update(UUID.randomUUID(), request));
        verify(jobInfoMapper, never()).insert(any(JobInfoEntity.class));
        String org = UUID.randomUUID().toString();
        UserContextHolder.set(new UserContext(UUID.randomUUID().toString(), "operator", "default",
                Set.of(), Set.of("job:log:clean"), false, org, "ORG", DataScopeType.ALL, Set.of(org)));
        assertEquals("jobLogCleanJob", service.create(request).getHandlerName());
    }
}
