package com.cudx.cloud.job.pg;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.api.job.dto.JobCallbackRequest;
import com.cudx.cloud.api.job.enums.JobHandleStatus;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.job.constant.JobStatusConstants;
import com.cudx.cloud.job.dto.JobInfoQuery;
import com.cudx.cloud.job.dto.JobInfoSaveRequest;
import com.cudx.cloud.job.dto.JobLogQuery;
import com.cudx.cloud.job.dto.JobPlan;
import com.cudx.cloud.job.entity.JobInfoEntity;
import com.cudx.cloud.job.entity.JobLogEntity;
import com.cudx.cloud.job.enums.JobExecutorType;
import com.cudx.cloud.job.enums.JobScheduleType;
import com.cudx.cloud.job.enums.JobTriggerStatus;
import com.cudx.cloud.job.mapper.JobInfoMapper;
import com.cudx.cloud.job.mapper.JobLogMapper;
import com.cudx.cloud.job.mapper.JobSchedulerLockMapper;
import com.cudx.cloud.job.scheduler.CudxJobSchedulerProperties;
import com.cudx.cloud.job.scheduler.JobAlarmService;
import com.cudx.cloud.job.scheduler.JobDispatcher;
import com.cudx.cloud.job.scheduler.JobSchedulerEngine;
import com.cudx.cloud.job.scheduler.ScheduleTimeCalculator;
import com.cudx.cloud.job.service.JobInfoService;
import com.cudx.cloud.job.service.JobLogService;
import com.cudx.cloud.job.service.impl.JobInfoServiceImpl;
import com.cudx.cloud.job.service.impl.JobLogServiceImpl;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

/**
 * 定时任务调度中心真实 PostgreSQL 18 集成测试：
 * 验证 {@code ON CONFLICT ... DO UPDATE} 分布式租约锁语义，以及
 * {@code FOR UPDATE SKIP LOCKED + make_interval} 并发抢占与停用任务过滤的真实数据库行为。
 */
@ExtendWith(JobPostgresEnvAvailableCondition.class)
@Import({JobLogServiceImpl.class, JobInfoServiceImpl.class, ScheduleTimeCalculator.class})
@SpringBootTest(
        classes = JobPgTestApplication.class,
        properties = {
                "spring.main.web-application-type=none",
                "spring.cloud.nacos.config.enabled=false",
                "spring.cloud.nacos.discovery.enabled=false"
        }
)
class JobSchedulerPostgresIntegrationTest {

    private static final String TEST_TENANT = "tc_job_pg_it";
    private static final String TEST_LOCK_PREFIX = "tc_job_lock_it_";

    private static final String EXTERNAL_URL = System.getProperty("cudx.pg.test.url", "");
    private static final String EXTERNAL_USER = System.getProperty("cudx.pg.test.username", "cudx");
    private static final String EXTERNAL_PASS = System.getProperty("cudx.pg.test.password", "cudx123456");

    private static PostgreSQLContainer pgContainer;

    @Autowired
    private JobSchedulerLockMapper lockMapper;

    @Autowired
    private JobInfoMapper jobInfoMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    static boolean isDatabaseAvailable() {
        if (!EXTERNAL_URL.isBlank()) {
            return true;
        }
        try {
            return DockerClientFactory.instance().isDockerAvailable();
        } catch (Exception ex) {
            return false;
        }
    }

    @DynamicPropertySource
    static void registerDatasourceProperties(DynamicPropertyRegistry registry) {
        String url;
        String username;
        String password;
        if (!EXTERNAL_URL.isBlank()) {
            url = EXTERNAL_URL;
            username = EXTERNAL_USER;
            password = EXTERNAL_PASS;
        } else {
            if (pgContainer == null) {
                DockerImageName image = DockerImageName.parse("pgvector/pgvector:pg18")
                        .asCompatibleSubstituteFor("postgres");
                pgContainer = new PostgreSQLContainer(image)
                        .withDatabaseName("cudx_job_pg_it")
                        .withUsername("cudx")
                        .withPassword("cudx123456");
                pgContainer.start();
            }
            url = pgContainer.getJdbcUrl();
            username = pgContainer.getUsername();
            password = pgContainer.getPassword();
        }
        ensureTablesInitialized(url, username, password);
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> username);
        registry.add("spring.datasource.password", () -> password);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
    }

    private static void ensureTablesInitialized(String url, String username, String password) {
        // 直接复用工程初始化脚本中的任务表定义，避免测试表与生产字段漂移。
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.isRegularFile(root.resolve("deploy/postgres/init.sql"))) {
            root = root.getParent();
        }
        if (root == null) {
            throw new IllegalStateException("找不到数据库初始化脚本");
        }
        String ddl;
        try {
            String sql = Files.readString(root.resolve("deploy/postgres/init.sql"));
            int start = sql.indexOf("CREATE TABLE IF NOT EXISTS job_center.job_info (");
            int end = sql.indexOf("COMMENT ON TABLE job_center.job_scheduler_lock", start);
            ddl = "CREATE SCHEMA IF NOT EXISTS job_center;\n" + sql.substring(start, end);
        } catch (IOException ex) {
            throw new IllegalStateException("读取调度表结构失败", ex);
        }
        try (Connection conn = DriverManager.getConnection(url, username, password);
             Statement stmt = conn.createStatement()) {
            stmt.execute(ddl);
        } catch (SQLException ex) {
            throw new IllegalStateException("初始化定时任务测试表结构失败", ex);
        }
    }

    @MockitoBean
    private JobSchedulerEngine scheduler;

    @MockitoBean
    private JobDispatcher dispatcher;

    @MockitoBean
    private JobAlarmService alarm;

    @Autowired
    private JobLogService logs;

    @Autowired
    private JobInfoService jobs;

    @Autowired
    private JobLogMapper logMapper;

    @BeforeEach
    void setUp() {
        assertTrue(AopUtils.isAopProxy(logs));
        assertTrue(AopUtils.isAopProxy(jobs));
        cleanTestData();
    }

    @AfterEach
    void tearDown() {
        cleanTestData();
    }

    @Test
    @DisplayName("真实 DB：分布式租约锁支持互斥、同节点重入续约与租约过期后接管")
    void schedulerLock_enforcesMutualExclusionReentryAndExpiredTakeover() {
        String lockName = TEST_LOCK_PREFIX + "watchdog";

        assertEquals(1, lockMapper.tryAcquire(lockName, 60L, "node-A"), "首次抢锁必须成功");
        assertEquals(0, lockMapper.tryAcquire(lockName, 60L, "node-B"), "租约未过期时其他节点抢锁必须失败");
        assertEquals(1, lockMapper.tryAcquire(lockName, 60L, "node-A"), "同一持锁节点续约必须成功");

        // 模拟租约过期
        jdbcTemplate.update(
                "UPDATE job_center.job_scheduler_lock SET locked_until = CURRENT_TIMESTAMP - interval '5 seconds' WHERE lock_name = ?",
                lockName
        );
        assertEquals(1, lockMapper.tryAcquire(lockName, 60L, "node-B"), "租约过期后其他节点必须能成功接管");
    }

    @Test
    @DisplayName("真实 DB：lockDueJobs 过滤暂停/未到期任务，且双并发事务下 FOR UPDATE SKIP LOCKED 不重复抢占")
    void lockDueJobs_filtersInactiveAndSkipsLockedRowsAcrossConcurrentTransactions() throws Exception {
        OffsetDateTime dbNow = jobInfoMapper.selectDbNow();
        UUID dueJob1 = insertJob("due_job_1", 1, dbNow.minusSeconds(10));
        UUID dueJob2 = insertJob("due_job_2", 1, dbNow.minusSeconds(5));
        UUID pausedJob = insertJob("paused_job", 0, dbNow.minusSeconds(20));
        UUID futureJob = insertJob("future_job", 1, dbNow.plusHours(2));

        // 限制查询在当前测试租户的到期任务：通过双并发事务同时抢占，验证两个事务拿到的任务互斥且绝不含暂停/远期任务
        CountDownLatch tx1Locked = new CountDownLatch(1);
        CountDownLatch releaseTx1 = new CountDownLatch(1);

        ExecutorService pool = UserContextHolder.wrapExecutor(Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual().name("job-lock-test-", 0).factory()));
        try {
            Future<List<JobInfoEntity>> f1 = pool.submit(() -> {
                TransactionTemplate tx = new TransactionTemplate(transactionManager);
                tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
                return tx.execute(status -> {
                    List<JobInfoEntity> locked = jobInfoMapper.lockDueJobs(30, 1);
                    tx1Locked.countDown();
                    try {
                        releaseTx1.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("并发抢占测试被中断", e);
                    }
                    return locked;
                });
            });

            assertTrue(tx1Locked.await(5, TimeUnit.SECONDS), "事务 1 应及时完成加锁");

            TransactionTemplate tx2 = new TransactionTemplate(transactionManager);
            tx2.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            List<JobInfoEntity> lockedByTx2 = tx2.execute(status -> jobInfoMapper.lockDueJobs(30, 10));

            releaseTx1.countDown();
            List<JobInfoEntity> lockedByTx1 = f1.get(5, TimeUnit.SECONDS);

            assertFalse(lockedByTx1.isEmpty(), "事务 1 应至少锁定 1 条到期任务");
            UUID id1 = lockedByTx1.get(0).getId();

            List<UUID> tx2Ids = lockedByTx2.stream().map(JobInfoEntity::getId).toList();
            assertFalse(tx2Ids.contains(id1), "SKIP LOCKED 必须跳过事务 1 已锁定的任务行");
            assertFalse(tx2Ids.contains(pausedJob), "暂停任务（status=0）绝不能被调度抢占");
            assertFalse(tx2Ids.contains(futureJob), "远期未到期任务绝不能被预读窗口抢占");
            assertTrue(id1.equals(dueJob1) || id1.equals(dueJob2) || tx2Ids.contains(dueJob1) || tx2Ids.contains(dueJob2));
            if (tx2Ids.contains(dueJob2) && id1.equals(dueJob1)) {
                assertNotEquals(id1, dueJob2);
            }
        } finally {
            releaseTx1.countDown();
            pool.close();
        }
    }

    private UUID insertJob(String code, int status, OffsetDateTime nextTriggerTime) {
        UUID id = UuidV7Util.nextId();
        JobInfoEntity entity = new JobInfoEntity();
        entity.setId(id);
        entity.setTenantId(TEST_TENANT);
        entity.setOrgId(UuidV7Util.nextId());
        entity.setOwnerUserId(UuidV7Util.nextId());
        entity.setJobCode(code + "_" + id.toString().substring(0, 8));
        entity.setJobName("IT-" + code);
        entity.setJobGroup("IT_GROUP");
        entity.setExecutorType("BEAN");
        entity.setServiceName("cudx-job-service");
        entity.setHandlerName("demoHandler");
        entity.setScheduleType("CRON");
        entity.setScheduleConf("0 0/5 * * * ?");
        entity.setRouteStrategy("FIRST");
        entity.setBlockStrategy("SERIAL_EXECUTION");
        entity.setMisfireStrategy("DO_NOTHING");
        entity.setTimeoutSeconds(60);
        entity.setRetryCount(0);
        entity.setStatus(status);
        entity.setNextTriggerTime(nextTriggerTime);
        entity.setCreatedBy("pg_it");
        entity.setCreatedAt(OffsetDateTime.now());
        entity.setUpdatedBy("pg_it");
        entity.setUpdatedAt(OffsetDateTime.now());
        entity.setDeleted(false);
        jobInfoMapper.insert(entity);
        return id;
    }

    private void cleanTestData() {
        jdbcTemplate.update("DELETE FROM job_center.job_plan WHERE tenant_id = ?", TEST_TENANT);
        jdbcTemplate.update("DELETE FROM job_center.job_log WHERE tenant_id = ?", TEST_TENANT);
        jdbcTemplate.update("DELETE FROM job_center.job_info WHERE tenant_id = ?", TEST_TENANT);
        jdbcTemplate.update("DELETE FROM job_center.job_scheduler_lock WHERE lock_name LIKE ?", TEST_LOCK_PREFIX + "%");
    }

    @Test
    @DisplayName("回调回滚不告警，失败提交只告警一次，迟到成功不能改写终态")
    void callbackIsIdempotentAfterCommit() {
        UUID jobId = insertJob("callback", 1, OffsetDateTime.now().plusHours(1));
        JobLogEntity log = new JobLogEntity();
        log.setId(UuidV7Util.nextId());
        log.setTenantId(TEST_TENANT);
        log.setJobId(jobId);
        log.setJobCode("callback");
        log.setJobName("回调测试");
        log.setScheduleVersion(0);
        log.setTriggerStatus(JobTriggerStatus.UNKNOWN.name());
        log.setTriggerMsg("投递结果待确认");
        log.setCreatedAt(OffsetDateTime.now());
        logMapper.insert(log);
        // 模拟首次投递后、失败回调抵达前修改任务并开启重试。
        jobInfoMapper.update(new LambdaUpdateWrapper<JobInfoEntity>()
                .eq(JobInfoEntity::getId, jobId)
                .set(JobInfoEntity::getScheduleVersion, 1)
                .set(JobInfoEntity::getRetryCount, 2));
        assertEquals(0, logMapper.selectById(log.getId()).getScheduleVersion());
        JobCallbackRequest failure = new JobCallbackRequest(log.getId(), JobHandleStatus.FAILED,
                "失\0败", null, OffsetDateTime.now(), 100L);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            logs.handleCallback(failure);
            verifyNoInteractions(alarm, scheduler);
            status.setRollbackOnly();
        });
        assertEquals(JobHandleStatus.WAITING.name(), logMapper.selectById(log.getId()).getHandleStatus());
        logs.handleCallback(failure);
        logs.handleCallback(failure);
        logs.handleCallback(new JobCallbackRequest(log.getId(), JobHandleStatus.SUCCESS, "迟到", null, null, null));
        JobLogEntity result = logMapper.selectById(log.getId());
        assertEquals(JobHandleStatus.FAILED.name(), result.getHandleStatus());
        assertEquals("失�败", result.getHandleMsg());
        // 业务执行失败同样能证明请求已送达。
        assertEquals(JobTriggerStatus.SUCCESS.name(), result.getTriggerStatus());
        assertEquals("执行器回调已确认送达", result.getTriggerMsg());
        verify(alarm).sendFailureAlarm(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq("失�败"));
        verifyNoMoreInteractions(alarm);
        verifyNoInteractions(scheduler);
    }

    @Test
    @Transactional(rollbackFor = Exception.class)
    @DisplayName("手动清理仅删除当前租户已完成的过期日志")
    void cleanupPreservesOtherTenantsAndActiveLogs() {
        UUID jobId = insertJob("cleanup", 1, OffsetDateTime.now().plusHours(1));
        UUID old = insertOldLog(jobId, TEST_TENANT, JobHandleStatus.SUCCESS);
        UUID active = insertOldLog(jobId, TEST_TENANT, JobHandleStatus.RUNNING);
        UUID other = insertOldLog(UuidV7Util.nextId(), TEST_TENANT + "_other", JobHandleStatus.SUCCESS);
        String orgId = UuidV7Util.nextId().toString();
        UserContext user = new UserContext(UuidV7Util.nextId().toString(), "operator", TEST_TENANT,
                Set.of(), Set.of("job:log:clean"), true, orgId, "ORG", DataScopeType.ALL, Set.of(orgId));
        UserContextHolder.runWith(user, () -> {
            assertEquals(1, logs.cleanBeforeDays(1));
            return null;
        });
        assertNull(logMapper.selectById(old));
        assertEquals(JobHandleStatus.RUNNING.name(), logMapper.selectById(active).getHandleStatus());
        assertEquals(TEST_TENANT + "_other", logMapper.selectById(other).getTenantId());
    }

    /**
     * 插入超过保留期的测试日志。
     *
     * @param jobId 任务标识
     * @param tenant 租户
     * @param state 执行状态
     * @return 日志标识
     */
    private UUID insertOldLog(UUID jobId, String tenant, JobHandleStatus state) {
        JobLogEntity log = new JobLogEntity();
        log.setId(UuidV7Util.nextId());
        log.setTenantId(tenant);
        log.setJobId(jobId);
        log.setJobCode("cleanup");
        log.setJobName("清理测试");
        log.setHandlerName("jobLogCleanJob");
        log.setTriggerTime(OffsetDateTime.now().minusDays(3));
        log.setCreatedAt(log.getTriggerTime());
        log.setHandleStatus(state.name());
        logMapper.insert(log);
        return log.getId();
    }

    @Test
    @Transactional(rollbackFor = Exception.class)
    @DisplayName("定时清理依据执行记录隔离租户，保留活动日志")
    void scheduledCleanupUsesExecutionTenant() {
        UUID jobId = insertJob("scheduled_clean", 1, OffsetDateTime.now().plusHours(1));
        UUID execution = insertOldLog(jobId, TEST_TENANT, JobHandleStatus.RUNNING);
        UUID other = insertOldLog(UuidV7Util.nextId(), TEST_TENANT + "_other", JobHandleStatus.SUCCESS);
        UUID old = insertOldLog(jobId, TEST_TENANT, JobHandleStatus.FAILED);
        assertEquals(1, logs.cleanForExecution(execution, 1));
        assertNull(logMapper.selectById(old));
        assertEquals(TEST_TENANT, logMapper.selectById(execution).getTenantId());
        assertEquals(TEST_TENANT + "_other", logMapper.selectById(other).getTenantId());
    }

    /** 误关联的失败日志可以完成状态流转，但不得使用其他租户的任务配置重试或告警。 */
    @Test
    void callbackDoesNotUseAnotherTenantsJob() {
        UUID jobId = insertJob("callback_scope", JobStatusConstants.STATUS_RUNNING, OffsetDateTime.now().plusHours(1));
        UUID logId = insertOldLog(jobId, TEST_TENANT + "_other", JobHandleStatus.RUNNING);
        try {
            logs.handleCallback(new JobCallbackRequest(logId, JobHandleStatus.FAILED,
                    "执行失败", null, OffsetDateTime.now(), null));
            assertEquals(JobHandleStatus.FAILED.name(), logMapper.selectById(logId).getHandleStatus());
            verifyNoInteractions(alarm, scheduler);
        } finally {
            jdbcTemplate.update("DELETE FROM job_center.job_log WHERE id = ? AND tenant_id = ?",
                    logId, TEST_TENANT + "_other");
        }
    }

    /** 截止时间早于数据库能存储的最早时间时，保留全部历史日志。 */
    @Test
    @Transactional(rollbackFor = Exception.class)
    void extremeRetentionPreservesHistory() {
        UUID jobId = insertJob("long_retention", JobStatusConstants.STATUS_RUNNING, OffsetDateTime.now().plusHours(1));
        UUID execution = insertOldLog(jobId, TEST_TENANT, JobHandleStatus.RUNNING);
        UUID old = insertOldLog(jobId, TEST_TENANT, JobHandleStatus.SUCCESS);
        assertEquals(0, logs.cleanForExecution(execution, Integer.MAX_VALUE));
        assertEquals(TEST_TENANT, logMapper.selectById(old).getTenantId());
        assertEquals(1, logs.cleanForExecution(execution, 1));
        assertNull(logMapper.selectById(old));
    }

    @Test
    @DisplayName("编辑未提交启停字段时保留运行状态，提交后唤醒并清空旧服务名")
    void editPreservesRunningStatusAndClearsBeanService() {
        UUID id = insertJob("edit", JobStatusConstants.STATUS_RUNNING, OffsetDateTime.now().plusHours(1));
        JobInfoEntity before = jobInfoMapper.selectById(id);
        String orgId = before.getOrgId().toString();
        UserContext user = new UserContext(before.getOwnerUserId().toString(), "operator", TEST_TENANT,
                Set.of(), Set.of("job:info:update"), true, orgId, "ORG", DataScopeType.ALL, Set.of(orgId));
        JobInfoSaveRequest edit = new JobInfoSaveRequest();
        edit.setJobCode(before.getJobCode());
        edit.setJobName("改为回调任务");
        edit.setExecutorType("HTTP");
        // 切换执行类型后，隐藏的表单字段仍可能携带原服务名。
        edit.setServiceName(before.getServiceName());
        edit.setHandlerName("http://127.0.0.1:8080/job");
        edit.setScheduleConf(before.getScheduleConf());
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            UserContextHolder.runWith(user, () -> jobs.update(id, edit));
            verifyNoInteractions(scheduler);
        });
        JobInfoEntity after = jobInfoMapper.selectById(id);
        assertEquals(JobStatusConstants.STATUS_RUNNING, after.getStatus());
        assertEquals(1, after.getScheduleVersion());
        assertNull(after.getServiceName());
        assertNotNull(after.getNextTriggerTime());
        verify(scheduler).wakeUp();

        // 模拟旧版本留下的服务名，验证按服务筛选不会误查 HTTP 任务。
        jobInfoMapper.update(new LambdaUpdateWrapper<JobInfoEntity>()
                .eq(JobInfoEntity::getId, id).set(JobInfoEntity::getServiceName, before.getServiceName()));
        JobInfoQuery query = new JobInfoQuery();
        query.setServiceName(before.getServiceName());
        assertTrue(UserContextHolder.runWith(user, () -> jobs.page(query)).records().stream()
                .noneMatch(row -> id.equals(row.getId())));
    }

    /** 极大超时配置不能导致整批超时巡检算术溢出。 */
    @Test
    @Transactional(rollbackFor = Exception.class)
    void shouldScanOtherLogsDespiteMaximumTimeout() {
        UUID jobId = insertJob("long_timeout", 1, OffsetDateTime.now().plusHours(1));
        jobInfoMapper.update(new LambdaUpdateWrapper<JobInfoEntity>()
                .eq(JobInfoEntity::getId, jobId)
                .set(JobInfoEntity::getTimeoutSeconds, Integer.MAX_VALUE));
        UUID waiting = insertOldLog(jobId, TEST_TENANT, JobHandleStatus.WAITING);
        UUID expired = insertOldLog(UuidV7Util.nextId(), TEST_TENANT, JobHandleStatus.RUNNING);
        List<UUID> ids = logMapper.lockTimedOutLogs().stream().map(JobLogEntity::getId).toList();
        assertTrue(ids.contains(expired));
        assertFalse(ids.contains(waiting));
    }

    /** 任务编辑和串行排队耗时不得导致运行中的任务提前超时。 */
    @Test
    @Transactional(rollbackFor = Exception.class)
    void shouldUseOriginalTimeoutAndActualStartTime() {
        UUID jobId = insertJob("edited_timeout", 1, OffsetDateTime.now().plusHours(1));
        UUID longRun = insertOldLog(jobId, TEST_TENANT, JobHandleStatus.RUNNING);
        UUID justStarted = insertOldLog(jobId, TEST_TENANT, JobHandleStatus.RUNNING);
        logMapper.update(new LambdaUpdateWrapper<JobLogEntity>()
                .eq(JobLogEntity::getId, longRun)
                .set(JobLogEntity::getTimeoutSeconds, Integer.MAX_VALUE));
        logMapper.update(new LambdaUpdateWrapper<JobLogEntity>()
                .eq(JobLogEntity::getId, justStarted)
                .set(JobLogEntity::getHandleStartTime, OffsetDateTime.now()));
        List<UUID> ids = logMapper.lockTimedOutLogs().stream().map(JobLogEntity::getId).toList();
        assertFalse(ids.contains(longRun));
        assertFalse(ids.contains(justStarted));
    }

    /** 模拟预读节点退出及接管节点事务失败，只有提交的消费生效。 */
    @Test
    void committedPlanSurvivesRollbackAndIsConsumedOnce() {
        UUID jobId = insertJob("recover", 1, OffsetDateTime.now().plusHours(1));
        var plan = new JobPlan(UuidV7Util.nextId(), TEST_TENANT, jobId, 0, "BEAN",
                OffsetDateTime.now().minusSeconds(1), null);
        jobInfoMapper.insertPlan(plan);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            assertEquals(1, jobInfoMapper.consumePlan(plan));
            status.setRollbackOnly();
        });
        JobPlan recovered = jobInfoMapper.duePlans(100).stream()
                .filter(item -> item.id().equals(plan.id())).findFirst().orElseThrow();
        assertEquals(1, jobInfoMapper.consumePlan(recovered));
        assertEquals(0, jobInfoMapper.consumePlan(plan));
    }

    /** 待重试的失败日志须保留参数，计划消费后方可清理。 */
    @Test
    @Transactional(rollbackFor = Exception.class)
    void retainsSourceUntilRetryIsConsumed() {
        UUID job = insertJob("retry", 1, OffsetDateTime.now().plusHours(1));
        UUID failed = insertOldLog(job, TEST_TENANT, JobHandleStatus.FAILED);
        UUID execution = insertOldLog(job, TEST_TENANT, JobHandleStatus.RUNNING);
        var plan = new JobPlan(UuidV7Util.nextId(), TEST_TENANT, job, 0, "BEAN",
                OffsetDateTime.now().minusSeconds(1), failed);
        jobInfoMapper.insertPlan(plan);
        assertEquals(0, logs.cleanForExecution(execution, 1));
        assertTrue(jobInfoMapper.duePlans(100).stream().anyMatch(row -> failed.equals(row.sourceLogId())));
        assertEquals(1, jobInfoMapper.consumePlan(plan));
        assertEquals(1, logs.cleanForExecution(execution, 1));
    }

    /** 未送达故障可恢复且幂等，回执未知时不自动重投。 */
    @Test
    @Transactional(rollbackFor = Exception.class)
    void retriesOnlyConfirmedDeliveryFailures() {
        UUID job = insertJob("unreachable", 1, OffsetDateTime.now().plusHours(1));
        jobInfoMapper.update(new LambdaUpdateWrapper<JobInfoEntity>()
                .eq(JobInfoEntity::getId, job).set(JobInfoEntity::getRetryCount, 1));
        UUID id = insertOldLog(job, TEST_TENANT, JobHandleStatus.WAITING);
        logMapper.update(new LambdaUpdateWrapper<JobLogEntity>()
                .eq(JobLogEntity::getId, id).set(JobLogEntity::getScheduleVersion, 0)
                .set(JobLogEntity::getTriggerStatus, JobTriggerStatus.UNKNOWN.name()));
        JobLogEntity entry = logMapper.selectById(id);
        assertEquals(0, logMapper.retryUndelivered(entry, UuidV7Util.nextId(), 0));
        logMapper.update(new LambdaUpdateWrapper<JobLogEntity>()
                .eq(JobLogEntity::getId, id).set(JobLogEntity::getTriggerStatus, JobTriggerStatus.DISPATCHING.name()));
        assertEquals(1, logMapper.retryUndelivered(entry, UuidV7Util.nextId(), 0));
        assertEquals(0, logMapper.retryUndelivered(entry, UuidV7Util.nextId(), 0));
        assertEquals(JobHandleStatus.FAILED.name(), logMapper.selectById(id).getHandleStatus());
        assertTrue(jobInfoMapper.duePlans(100).stream().anyMatch(plan -> id.equals(plan.sourceLogId())));
    }

    /** 两个独立调度节点同时消费同一批计划，包含模拟崩溃遗留的一次性任务。 */
    @Test
    void concurrentSchedulersRecoverDisconnectedClaimWithoutDuplicateDelivery() throws Exception {
        int count = 200;
        var plans = new ArrayList<JobPlan>();
        UUID job = insertJob("load", 1, OffsetDateTime.now().plusHours(1));
        UUID once = insertJob("once_recovery", 0, null);
        jobInfoMapper.update(new LambdaUpdateWrapper<JobInfoEntity>().eq(JobInfoEntity::getId, once)
                .set(JobInfoEntity::getScheduleType, "ONCE"));
        OffsetDateTime due = jobInfoMapper.selectDbNow().minusSeconds(1);
        for (int index = 0; index < count; index++) {
            var plan = new JobPlan(UuidV7Util.nextId(), TEST_TENANT, index == 0 ? once : job,
                    0, "BEAN", due, null);
            jobInfoMapper.insertPlan(plan);
            plans.add(plan);
        }
        disconnectBeforeCommit(plans.getFirst());
        var recovered = jobInfoMapper.duePlans(count).stream()
                .filter(plan -> TEST_TENANT.equals(plan.tenantId())).toList();
        assertEquals(count, recovered.size());

        var receipts = ConcurrentHashMap.<UUID>newKeySet();
        var onceCalls = new AtomicInteger();
        var calls = new AtomicInteger();
        var delivered = new CountDownLatch(count);
        org.mockito.Mockito.when(dispatcher.dispatch(org.mockito.ArgumentMatchers.any())).thenAnswer(invocation -> {
            JobDispatcher.DispatchCommand command = invocation.getArgument(0);
            UUID logId = command.claimedLog().getId();
            if (once.equals(command.job().getId())) {
                onceCalls.incrementAndGet();
            }
            calls.incrementAndGet();
            receipts.add(logId);
            delivered.countDown();
            return logId;
        });
        JobSchedulerEngine first = testNode(count);
        JobSchedulerEngine second = testNode(count);
        try (ExecutorService nodes = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            Future<?> a = nodes.submit(UserContextHolder.wrap(() -> submitBatch(first, recovered, start)));
            Future<?> b = nodes.submit(UserContextHolder.wrap(() -> submitBatch(second, recovered, start)));
            start.countDown();
            a.get(10, TimeUnit.SECONDS);
            b.get(10, TimeUnit.SECONDS);
            assertTrue(delivered.await(25, TimeUnit.SECONDS));
        } finally {
            first.stop();
            second.stop();
        }
        assertEquals(count, calls.get());
        assertEquals(count, receipts.size());
        assertEquals(1, onceCalls.get());
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM job_center.job_plan WHERE tenant_id = ?", Integer.class, TEST_TENANT));
        assertEquals(count, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM job_center.job_log WHERE tenant_id = ?", Integer.class, TEST_TENANT));
    }

    /**
     * 使用独立连接中断尚未提交的消费，不影响连接池或其他会话。
     *
     * @param plan 测试计划
     * @throws SQLException 数据库访问失败
     */
    private void disconnectBeforeCommit(JobPlan plan) throws SQLException {
        String url = EXTERNAL_URL.isBlank() ? pgContainer.getJdbcUrl() : EXTERNAL_URL;
        String user = EXTERNAL_URL.isBlank() ? pgContainer.getUsername() : EXTERNAL_USER;
        String password = EXTERNAL_URL.isBlank() ? pgContainer.getPassword() : EXTERNAL_PASS;
        try (Connection connection = DriverManager.getConnection(url, user, password);
             var statement = connection.prepareStatement(
                     "DELETE FROM job_center.job_plan WHERE tenant_id = ? AND id = ?")) {
            connection.setAutoCommit(false);
            statement.setString(1, TEST_TENANT);
            statement.setObject(2, plan.id());
            assertEquals(1, statement.executeUpdate());
            connection.abort(Runnable::run);
        }
    }

    /**
     * 节点各自持有独立的线程池与本地排队集合。
     *
     * @param batch 批次大小
     * @return 测试调度节点
     */
    private JobSchedulerEngine testNode(int batch) {
        var properties = new CudxJobSchedulerProperties();
        properties.setBatchSize(batch);
        properties.setDispatchConcurrency(4);
        return new JobSchedulerEngine(properties, jobInfoMapper, logMapper, new ScheduleTimeCalculator(),
                dispatcher, alarm, new TransactionTemplate(transactionManager));
    }

    /**
     * 同步开始竞争，限定在本测试的租户计划内。
     *
     * @param node 调度节点
     * @param plans 恢复的到期计划
     * @param start 起跑信号
     */
    private void submitBatch(JobSchedulerEngine node, List<JobPlan> plans, CountDownLatch start) {
        try {
            assertTrue(start.await(3, TimeUnit.SECONDS));
            for (JobPlan plan : plans) {
                ReflectionTestUtils.invokeMethod(node, "submitPlan", plan);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError("并发测试被中断", ex);
        }
    }

    /** 同步请求占满首批时，普通任务和重试仍应同时获得恢复机会。 */
    @Test
    @Transactional(rollbackFor = Exception.class)
    void recoversEachDispatchPoolIndependently() {
        UUID job = insertJob("fair", 1, OffsetDateTime.now().plusHours(1));
        UUID failed = insertOldLog(job, TEST_TENANT, JobHandleStatus.FAILED);
        OffsetDateTime due = jobInfoMapper.selectDbNow().minusMinutes(1);
        var first = new JobPlan(UuidV7Util.nextId(), TEST_TENANT, job, 0, "HTTP", due, null);
        var second = new JobPlan(UuidV7Util.nextId(), TEST_TENANT, job, 0, "HTTP", due.plusSeconds(1), null);
        var normal = new JobPlan(UuidV7Util.nextId(), TEST_TENANT, job, 0, "BEAN", due.plusSeconds(2), null);
        var retry = new JobPlan(UuidV7Util.nextId(), TEST_TENANT, job, 0, "HTTP", due.plusSeconds(3), failed);
        List.of(first, second, normal, retry).forEach(jobInfoMapper::insertPlan);

        var ids = jobInfoMapper.duePlans(1).stream().map(JobPlan::id).toList();
        assertEquals(3, ids.size());
        assertTrue(ids.containsAll(List.of(first.id(), normal.id(), retry.id())));
    }

    /** 等待同步响应期间不能按执行器的短回执期限提前告警。 */
    @Test
    @Transactional(rollbackFor = Exception.class)
    void shouldAllowHttpResponseWindow() {
        UUID job = insertJob("http_window", 1, OffsetDateTime.now().plusHours(1));
        UUID http = insertOldLog(job, TEST_TENANT, JobHandleStatus.WAITING);
        UUID bean = insertOldLog(job, TEST_TENANT, JobHandleStatus.WAITING);
        UUID manual = insertOldLog(job, TEST_TENANT, JobHandleStatus.WAITING);
        logMapper.update(new LambdaUpdateWrapper<JobLogEntity>()
                .eq(JobLogEntity::getId, manual)
                .set(JobLogEntity::getTriggerStatus, JobTriggerStatus.PENDING.name()));
        String target = "https://example.test/hook";
        logMapper.update(new LambdaUpdateWrapper<JobLogEntity>()
                .in(JobLogEntity::getId, http, bean)
                .set(JobLogEntity::getTriggerTime, OffsetDateTime.now().minusSeconds(45))
                .set(JobLogEntity::getTimeoutSeconds, 90)
                .set(JobLogEntity::getExecutorAddress, target)
                .set(JobLogEntity::getTriggerStatus, JobTriggerStatus.DISPATCHING.name()));
        logMapper.update(new LambdaUpdateWrapper<JobLogEntity>()
                .eq(JobLogEntity::getId, http).set(JobLogEntity::getHandlerName, target));
        List<UUID> ids = logMapper.lockStaleDispatchingLogs(30).stream().map(JobLogEntity::getId).toList();
        assertTrue(ids.contains(bean));
        assertTrue(ids.contains(manual));
        assertFalse(ids.contains(http));
        logMapper.update(new LambdaUpdateWrapper<JobLogEntity>()
                .eq(JobLogEntity::getId, http)
                .set(JobLogEntity::getTriggerTime, OffsetDateTime.now().minusMinutes(3)));
        assertTrue(logMapper.lockStaleDispatchingLogs(30).stream().anyMatch(log -> http.equals(log.getId())));
        // 认领后经历等待的请求，应从实际开始时间计算响应窗口。
        logMapper.update(new LambdaUpdateWrapper<JobLogEntity>()
                .eq(JobLogEntity::getId, http)
                .set(JobLogEntity::getHandleStartTime, OffsetDateTime.now().minusSeconds(5)));
        assertFalse(logMapper.lockStaleDispatchingLogs(30).stream().anyMatch(log -> http.equals(log.getId())));
    }

    /** 人工终止时，仅统计处理器实际执行时间。 */
    @Test
    @Transactional(rollbackFor = Exception.class)
    void killExcludesQueueTime() {
        UUID job = insertJob("kill_duration", 1, OffsetDateTime.now().plusHours(1));
        UUID id = insertOldLog(job, TEST_TENANT, JobHandleStatus.RUNNING);
        logMapper.update(new LambdaUpdateWrapper<JobLogEntity>()
                .eq(JobLogEntity::getId, id)
                .set(JobLogEntity::getHandleStartTime, OffsetDateTime.now().minusMinutes(1)));
        String org = UuidV7Util.nextId().toString();
        UserContext user = new UserContext(UuidV7Util.nextId().toString(), "operator", TEST_TENANT,
                Set.of(), Set.of("job:log:kill"), true, org, "ORG", DataScopeType.ALL, Set.of(org));
        UUID waiting = insertOldLog(job, TEST_TENANT, JobHandleStatus.WAITING);
        UserContextHolder.runWith(user, () -> logs.kill(id));
        UserContextHolder.runWith(user, () -> logs.kill(waiting));
        assertEquals(0L, logMapper.selectById(waiting).getDurationMs());
        JobLogEntity result = logMapper.selectById(id);
        assertEquals(JobHandleStatus.KILLED.name(), result.getHandleStatus());
        assertEquals(java.time.Duration.between(result.getHandleStartTime(), result.getHandleEndTime()).toMillis(),
                result.getDurationMs());
    }

    /** 本人范围优先按归属人判断，没有当前组织时只能访问无组织的本人任务。 */
    @Test
    @Transactional(rollbackFor = Exception.class)
    void selfScopeRespectsOwnerAndActiveOrg() {
        UUID id = insertJob("owner_scope", 1, OffsetDateTime.now().plusHours(1));
        JobInfoEntity job = jobInfoMapper.selectById(id);
        String org = job.getOrgId().toString();
        UserContext sameName = new UserContext(UuidV7Util.nextId().toString(), job.getCreatedBy(), TEST_TENANT,
                Set.of(), Set.of(), false, org, "ORG", DataScopeType.SELF, Set.of(org));
        UserContext noOrg = new UserContext(job.getOwnerUserId().toString(), "owner", TEST_TENANT,
                Set.of(), Set.of(), false, null, null, DataScopeType.SELF, Set.of());
        UserContext orgMember = new UserContext(UuidV7Util.nextId().toString(), "member", TEST_TENANT,
                Set.of(), Set.of(), false, org, "ORG", DataScopeType.ORG, Set.of(org));
        assertEquals(id, UserContextHolder.runWith(orgMember, () -> jobs.page(null)).records().getFirst().getId());
        assertTrue(UserContextHolder.runWith(sameName, () -> jobs.page(null)).records().isEmpty());
        assertTrue(UserContextHolder.runWith(noOrg, () -> jobs.page(null)).records().isEmpty());
        jobInfoMapper.update(new LambdaUpdateWrapper<JobInfoEntity>()
                .eq(JobInfoEntity::getId, id).set(JobInfoEntity::getOrgId, null));
        assertTrue(UserContextHolder.runWith(orgMember, () -> jobs.page(null)).records().isEmpty());
        assertEquals(id, UserContextHolder.runWith(noOrg, () -> jobs.page(null)).records().getFirst().getId());
        jobInfoMapper.update(new LambdaUpdateWrapper<JobInfoEntity>()
                .eq(JobInfoEntity::getId, id).set(JobInfoEntity::getOwnerUserId, null));
        assertEquals(id, UserContextHolder.runWith(sameName, () -> jobs.page(null)).records().getFirst().getId());
    }

    /** 相同时间戳跨页时，以主键倒序保证任务和日志不重复、不遗漏。 */
    @Test
    @Transactional(rollbackFor = Exception.class)
    void stablePagesForTiedTimestamps() {
        String org = UuidV7Util.nextId().toString();
        UserContext user = new UserContext(UuidV7Util.nextId().toString(), "operator", TEST_TENANT,
                Set.of(), Set.of(), true, org, "ORG", DataScopeType.ALL, Set.of(org));
        List<UUID> jobIds = new ArrayList<>();
        List<UUID> logIds = new ArrayList<>();
        OffsetDateTime time = OffsetDateTime.now();
        for (int i = 0; i < 12; i++) {
            UUID id = insertJob("page" + i, 1, time.plusHours(1));
            jobIds.add(id);
            logIds.add(insertOldLog(id, TEST_TENANT, JobHandleStatus.SUCCESS));
        }
        jobInfoMapper.update(new LambdaUpdateWrapper<JobInfoEntity>()
                .in(JobInfoEntity::getId, jobIds).set(JobInfoEntity::getCreatedAt, time));
        logMapper.update(new LambdaUpdateWrapper<JobLogEntity>()
                .in(JobLogEntity::getId, logIds).set(JobLogEntity::getTriggerTime, time));
        JobInfoQuery infoQuery = new JobInfoQuery();
        JobLogQuery logQuery = new JobLogQuery();
        infoQuery.setSize(4);
        logQuery.setSize(4);
        List<UUID> actualJobs = new ArrayList<>();
        List<UUID> actualLogs = new ArrayList<>();
        for (int page = 1; page <= 3; page++) {
            infoQuery.setPage(page);
            logQuery.setPage(page);
            UserContextHolder.runWith(user, () -> jobs.page(infoQuery)).records()
                    .forEach(job -> actualJobs.add(job.getId()));
            UserContextHolder.runWith(user, () -> logs.page(logQuery)).records()
                    .forEach(entry -> actualLogs.add(entry.getId()));
        }
        assertEquals(jobIds.size(), Set.copyOf(actualJobs).size());
        assertEquals(logIds.size(), Set.copyOf(actualLogs).size());
        assertEquals(jobIds.stream().sorted(java.util.Comparator.reverseOrder()).toList(), actualJobs);
        assertEquals(logIds.stream().sorted(java.util.Comparator.reverseOrder()).toList(), actualLogs);
    }

    /** 缺失状态和重复的开始回调均不得改变已确定的执行窗口。 */
    @Test
    @Transactional(rollbackFor = Exception.class)
    void callbackReplayPreservesExecutionWindow() {
        UUID jobId = insertJob("callback_window", 1, OffsetDateTime.now().plusHours(1));
        UUID id = insertOldLog(jobId, TEST_TENANT, JobHandleStatus.WAITING);
        OffsetDateTime start = OffsetDateTime.now().minusMinutes(1).withNano(0);
        logs.handleCallback(new JobCallbackRequest(id, null, "无状态", start, start, -1L));
        JobLogEntity waiting = logMapper.selectById(id);
        assertNull(waiting.getHandleStartTime());
        assertNull(waiting.getHandleEndTime());
        assertNull(waiting.getDurationMs());

        logs.handleCallback(new JobCallbackRequest(id, JobHandleStatus.RUNNING, "首次开始", start, start, 5L));
        logs.handleCallback(new JobCallbackRequest(id, JobHandleStatus.RUNNING, "重复开始", start.plusMinutes(1), null, null));
        JobLogEntity running = logMapper.selectById(id);
        assertEquals(start.toInstant(), running.getHandleStartTime().toInstant());
        assertEquals("首次开始", running.getHandleMsg());
        assertNull(running.getHandleEndTime());
        assertNull(running.getDurationMs());
        logs.handleCallback(new JobCallbackRequest(id, JobHandleStatus.SUCCESS, "完成", start, start.plusSeconds(1), 1000L));
        assertEquals(JobHandleStatus.SUCCESS.name(), logMapper.selectById(id).getHandleStatus());
    }

    /** 任务操作权限不能替代租户级日志清理权限，受限组织也不能触发全租户清理。 */
    @Test
    @Transactional(rollbackFor = Exception.class)
    void restrictsTenantCleanupActions() {
        UUID id = insertJob("tenant_cleanup", 0, null);
        JobInfoEntity job = jobInfoMapper.selectById(id);
        String org = job.getOrgId().toString();
        jobInfoMapper.update(new LambdaUpdateWrapper<JobInfoEntity>()
                .eq(JobInfoEntity::getId, id).set(JobInfoEntity::getHandlerName, JobLogService.CLEAN_HANDLER));
        UserContext operator = new UserContext(job.getOwnerUserId().toString(), "operator", TEST_TENANT,
                Set.of(), Set.of("job:info:trigger", "job:info:toggle"), false, org, "ORG", DataScopeType.ALL, Set.of(org));
        UserContext limited = new UserContext(job.getOwnerUserId().toString(), "operator", TEST_TENANT,
                Set.of(), Set.of("job:info:trigger", "job:log:clean"), false, org, "ORG", DataScopeType.ORG, Set.of(org));
        assertThrows(BusinessException.class, () -> UserContextHolder.runWith(operator, () -> jobs.triggerOnce(id, null)));
        assertThrows(BusinessException.class, () -> UserContextHolder.runWith(limited, () -> jobs.triggerOnce(id, null)));
        assertThrows(BusinessException.class, () -> UserContextHolder.runWith(operator, () -> jobs.start(id)));
        verifyNoInteractions(dispatcher);
    }

    /** 预读可能被暂停或改版作废，只能在实际认领执行日志时推进上次触发时间。 */
    @Test
    @Transactional(rollbackFor = Exception.class)
    void recordsLastTriggerOnlyWhenClaimingExecution() {
        JobSchedulerEngine node = testNode(10);
        try {
            OffsetDateTime now = jobInfoMapper.selectDbNow();
            UUID id = insertJob("claim_time", 1, now.minusSeconds(1));
            ReflectionTestUtils.invokeMethod(node, "claimDueJobsInTx");
            JobPlan plan = jobInfoMapper.duePlans(10).stream()
                    .filter(item -> id.equals(item.jobId())).findFirst().orElseThrow();
            assertNull(jobInfoMapper.selectById(id).getLastTriggerTime());
            assertNotNull(ReflectionTestUtils.invokeMethod(node, "claimDispatchInTx", plan));
            JobLogEntity entry = logMapper.selectOne(new LambdaQueryWrapper<JobLogEntity>()
                    .eq(JobLogEntity::getJobId, id));
            assertEquals(entry.getTriggerTime(), jobInfoMapper.selectById(id).getLastTriggerTime());
        } finally {
            node.stop();
        }
    }

    /**
     * 仅在专用空测试库启用，真实扫描器会处理所有租户的到期记录。
     *
     * @param directory 子进程输出目录
     * @throws Exception 节点启动、通信或回收失败
     */
    @Test
    @EnabledIfSystemProperty(named = "cudx.pg.cluster", matches = "true")
    @DisplayName("三个独立进程：预读节点崩溃后，两个存活节点接管计划并并发扫描新任务")
    void clusterRecoversPlansAndDispatchesOnce(@TempDir(cleanup = CleanupMode.ON_SUCCESS) Path directory) throws Exception {
        assertEquals(Boolean.TRUE, jdbcTemplate.queryForObject("""
                SELECT NOT EXISTS (SELECT 1 FROM job_center.job_info)
                   AND NOT EXISTS (SELECT 1 FROM job_center.job_plan)
                   AND NOT EXISTS (SELECT 1 FROM job_center.job_log)
                """, Boolean.class), "多进程调度测试必须使用独立空库");
        var received = new ConcurrentHashMap<String, Integer>();
        HttpServer target = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 128);
        target.createContext("/", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                received.merge(exchange.getRequestURI().getPath(), 1, Integer::sum);
                exchange.sendResponseHeaders(204, -1);
            }
        });
        target.start();
        try (var leader = launchNode(directory, "a");
             var first = launchNode(directory, "b");
             var second = launchNode(directory, "c")) {
            leader.awaitReady();
            first.awaitReady();
            second.awaitReady();
            int backlog = 20;
            int total = 100;
            int port = target.getAddress().getPort();
            var due = jobInfoMapper.selectDbNow().plusSeconds(6);
            for (int i = 0; i < backlog; i++) {
                insertClusterJob(i, port, due);
            }
            leader.begin();
            await().atMost(Duration.ofSeconds(5)).until(() -> clusterPlans() == backlog);
            leader.process().destroyForcibly();
            assertTrue(leader.process().waitFor(5, TimeUnit.SECONDS));
            assertEquals(backlog, clusterPlans());
            assertTrue(received.isEmpty());

            // 新任务与崩溃节点留下的计划由两个独立进程竞争处理。
            for (int i = backlog; i < total; i++) {
                insertClusterJob(i, port, due);
            }
            first.begin();
            second.begin();
            await().atMost(Duration.ofSeconds(40)).until(() -> total == jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM job_center.job_log WHERE tenant_id = ? AND handle_status = ?",
                    Integer.class, TEST_TENANT, JobHandleStatus.SUCCESS.name()));
            int left = first.finish();
            int right = second.finish();
            LoggerFactory.getLogger(getClass()).info("多进程调度验证：接管计划={}，节点B={}，节点C={}，回调路径={}，剩余计划={}",
                    backlog, left, right, received.size(), clusterPlans());
            assertTrue(left > 0 && right > 0, "两个存活节点都应实际派发任务");
            assertEquals(total, left + right);
            assertEquals(0, clusterPlans());
            assertEquals(total, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM job_center.job_log WHERE tenant_id = ?", Integer.class, TEST_TENANT));
            assertEquals(total, received.size());
            for (int i = 0; i < total; i++) {
                assertEquals(1, received.get("/" + i), "任务编号 " + i);
            }
        } finally {
            target.stop(0);
        }
    }

    /**
     * 写入有独立回调路径的一次性任务。
     *
     * @param index 任务序号
     * @param port 接收端端口
     * @param due 统一触发时间
     */
    private void insertClusterJob(int index, int port, OffsetDateTime due) {
        UUID id = insertJob("cluster_" + index, JobStatusConstants.STATUS_RUNNING, due);
        jobInfoMapper.update(new LambdaUpdateWrapper<JobInfoEntity>()
                .eq(JobInfoEntity::getId, id)
                .set(JobInfoEntity::getExecutorType, JobExecutorType.HTTP.name())
                .set(JobInfoEntity::getServiceName, null)
                .set(JobInfoEntity::getHandlerName, "http://127.0.0.1:" + port + "/" + index)
                .set(JobInfoEntity::getScheduleType, JobScheduleType.ONCE.name())
                .set(JobInfoEntity::getScheduleConf, due.toString()));
    }

    /**
     * 查询已提交但尚未认领的调度计划。
     *
     * @return 剩余计划数
     */
    private int clusterPlans() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM job_center.job_plan WHERE tenant_id = ?",
                Integer.class, TEST_TENANT);
    }

    /**
     * 通过参数文件避免长类路径超出系统命令行限制。
     *
     * @param dir 临时目录
     * @param name 节点名称
     * @return 独立调度进程
     * @throws IOException 启动失败
     */
    private ClusterProcess launchNode(Path dir, String name) throws IOException {
        Path args = dir.resolve(name + ".args");
        Path ready = dir.resolve(name + ".ready");
        Path count = dir.resolve(name + ".count");
        Path output = dir.resolve(name + ".log");
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Files.writeString(args, "-cp \"" + classpath.replace('\\', '/') + "\"");
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx256m", "@" + args, JobClusterNode.class.getName(), ready.toString(), count.toString());
        var env = builder.environment();
        env.put("SPRING_DATASOURCE_URL", EXTERNAL_URL.isBlank() ? pgContainer.getJdbcUrl() : EXTERNAL_URL);
        env.put("SPRING_DATASOURCE_USERNAME", EXTERNAL_URL.isBlank() ? pgContainer.getUsername() : EXTERNAL_USER);
        env.put("SPRING_DATASOURCE_PASSWORD", EXTERNAL_URL.isBlank() ? pgContainer.getPassword() : EXTERNAL_PASS);
        return new ClusterProcess(builder.redirectErrorStream(true).redirectOutput(output.toFile()).start(),
                ready, count, output);
    }

    /** 负责调度子进程的同步启动及异常回收。 */
    private record ClusterProcess(Process process, Path ready, Path count, Path output) implements AutoCloseable {
        /** 等待应用上下文初始化成功。 */
        void awaitReady() {
            await().atMost(Duration.ofSeconds(60)).until(() -> {
                assertTrue(process.isAlive(), () -> "节点提前退出，日志文件 " + output);
                return Files.exists(ready);
            });
        }

        /**
         * 发出调度启动信号。
         *
         * @throws IOException 通信失败
         */
        void begin() throws IOException {
            process.getOutputStream().write(1);
            process.getOutputStream().flush();
        }

        /**
         * 请求节点排空派发池，读取最终派发次数。
         *
         * @return 实际派发次数
         * @throws Exception 通信失败或等待被中断
         */
        int finish() throws Exception {
            process.getOutputStream().close();
            assertTrue(process.waitFor(30, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue());
            return Integer.parseInt(Files.readString(count));
        }

        /** {@inheritDoc} */
        @Override
        public void close() throws InterruptedException {
            if (process.isAlive()) {
                process.destroyForcibly();
                assertTrue(process.waitFor(10, TimeUnit.SECONDS));
            }
        }
    }
}
