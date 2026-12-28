package com.cudx.cloud.job.pg;

import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.job.entity.JobInfoEntity;
import com.cudx.cloud.job.mapper.JobInfoMapper;
import com.cudx.cloud.job.mapper.JobSchedulerLockMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 定时任务调度中心真实 PostgreSQL 18 集成测试：
 * 验证 {@code ON CONFLICT ... DO UPDATE} 分布式租约锁语义，以及
 * {@code FOR UPDATE SKIP LOCKED + make_interval} 并发抢占与停用任务过滤的真实数据库行为。
 */
@ExtendWith(JobPostgresEnvAvailableCondition.class)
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
        } catch (Throwable ex) {
            return false;
        }
    }

    @DynamicPropertySource
    static void registerDatasourceProperties(DynamicPropertyRegistry registry) {
        if (!EXTERNAL_URL.isBlank()) {
            registry.add("spring.datasource.url", () -> EXTERNAL_URL);
            registry.add("spring.datasource.username", () -> EXTERNAL_USER);
            registry.add("spring.datasource.password", () -> EXTERNAL_PASS);
            registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
            return;
        }
        if (pgContainer == null) {
            pgContainer = new PostgreSQLContainer("postgres:18-alpine")
                    .withDatabaseName("cudx_job_pg_it")
                    .withUsername("cudx")
                    .withPassword("cudx123456");
            pgContainer.start();
        }
        registry.add("spring.datasource.url", pgContainer::getJdbcUrl);
        registry.add("spring.datasource.username", pgContainer::getUsername);
        registry.add("spring.datasource.password", pgContainer::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
    }

    @BeforeEach
    void setUp() {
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

        ExecutorService pool = Executors.newFixedThreadPool(2);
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
            pool.shutdownNow();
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
        jdbcTemplate.update("DELETE FROM job_center.job_info WHERE tenant_id = ?", TEST_TENANT);
        jdbcTemplate.update("DELETE FROM job_center.job_scheduler_lock WHERE lock_name LIKE ?", TEST_LOCK_PREFIX + "%");
    }
}
