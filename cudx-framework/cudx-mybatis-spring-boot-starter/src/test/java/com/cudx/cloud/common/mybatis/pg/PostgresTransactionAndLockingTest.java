package com.cudx.cloud.common.mybatis.pg;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.common.util.UuidV7Util;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PostgreSQL Testcontainers 集成测试：验证事务原子回滚、CAS 局部更新防并发覆盖、
 * {@code FOR UPDATE} 行锁串行化及 {@code FOR UPDATE SKIP LOCKED} 无冲突并发领取。
 */
class PostgresTransactionAndLockingTest extends PostgresTestcontainersSupport {

    private static final String TENANT = "tenant-pg-tx";

    @Autowired
    private PgTestRecordMapper recordMapper;

    @Autowired
    private PgTestDetailMapper detailMapper;

    @Autowired
    private PgTestTransactionalService transactionalService;

    @BeforeEach
    void setUp() {
        TestTenantSwitch.disable();
        detailMapper.delete(new LambdaQueryWrapper<PgTestDetailEntity>()
                .eq(PgTestDetailEntity::getTenantId, TENANT));
        recordMapper.delete(new LambdaQueryWrapper<PgTestRecordEntity>()
                .eq(PgTestRecordEntity::getTenantId, TENANT));
    }

    @Test
    @DisplayName("@Transactional(rollbackFor = Exception.class) 在运行时异常与受检异常下均原子回滚多表写入")
    void transactionalRollback_rollsBackOnRuntimeAndCheckedExceptions() {
        UUID runtimeRecordId = UuidV7Util.nextId();
        UUID runtimeDetailId = UuidV7Util.nextId();
        assertThrows(IllegalStateException.class, () -> transactionalService.insertPairAndThrowRuntime(
                buildRecord(runtimeRecordId, "tx-runtime", "PENDING", 1),
                buildDetail(runtimeDetailId, runtimeRecordId, "detail-runtime")));
        assertNull(recordMapper.selectById(runtimeRecordId), "运行时异常必须回滚主表写入");
        assertNull(detailMapper.selectById(runtimeDetailId), "运行时异常必须回滚明细表写入");

        UUID checkedRecordId = UuidV7Util.nextId();
        UUID checkedDetailId = UuidV7Util.nextId();
        assertThrows(IOException.class, () -> transactionalService.insertPairAndThrowChecked(
                buildRecord(checkedRecordId, "tx-checked", "PENDING", 1),
                buildDetail(checkedDetailId, checkedRecordId, "detail-checked")));
        assertNull(recordMapper.selectById(checkedRecordId), "rollbackFor=Exception.class 必须回滚受检异常的主表写入");
        assertNull(detailMapper.selectById(checkedDetailId), "rollbackFor=Exception.class 必须回滚受检异常的明细表写入");
    }

    @Test
    @DisplayName("REQUIRES_NEW 独立事务提交后不受外层事务回滚影响")
    void requiresNew_commitsIndependentlyWhenOuterTransactionRollsBack() {
        UUID outerRecordId = UuidV7Util.nextId();
        UUID innerDetailId = UuidV7Util.nextId();

        assertThrows(IllegalStateException.class, () -> transactionalService.insertMainAndRequiresNewDetailThenFail(
                transactionalService,
                buildRecord(outerRecordId, "tx-outer", "PENDING", 1),
                buildDetail(innerDetailId, outerRecordId, "detail-requires-new")));

        assertNull(recordMapper.selectById(outerRecordId), "外层主表写入应被回滚");
        PgTestDetailEntity committedDetail = detailMapper.selectById(innerDetailId);
        assertNotNull(committedDetail, "REQUIRES_NEW 子事务提交的明细应保留");
        assertEquals("detail-requires-new", committedDetail.getNote());
    }

    @Test
    @DisplayName("多线程 CAS 局部更新抢占同一行状态时严格保证仅 1 个线程成功，且不同字段组局部更新互不覆盖")
    void concurrentPartialUpdate_casSingleWinnerAndNoLostUpdate() throws Exception {
        UUID targetId = UuidV7Util.nextId();
        recordMapper.insert(buildRecord(targetId, "cas-target", "PENDING", 1));

        int workerCount = 8;
        CountDownLatch startGate = new CountDownLatch(1);
        AtomicInteger winners = new AtomicInteger(0);

        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Callable<Integer>> tasks = new ArrayList<>(workerCount);
            for (int i = 0; i < workerCount; i++) {
                tasks.add(() -> {
                    startGate.await(5, TimeUnit.SECONDS);
                    int rows = recordMapper.update(new LambdaUpdateWrapper<PgTestRecordEntity>()
                            .eq(PgTestRecordEntity::getId, targetId)
                            .eq(PgTestRecordEntity::getStatus, "PENDING")
                            .set(PgTestRecordEntity::getStatus, "CLAIMED"));
                    if (rows == 1) {
                        winners.incrementAndGet();
                    }
                    return rows;
                });
            }
            List<Future<Integer>> futures = new ArrayList<>(workerCount);
            for (Callable<Integer> task : tasks) {
                futures.add(pool.submit(task));
            }
            startGate.countDown();
            for (Future<Integer> future : futures) {
                future.get(10, TimeUnit.SECONDS);
            }
        }

        assertEquals(1, winners.get(), "CAS 状态流转只允许唯一 1 个并发线程抢占成功");

        // 双线程分别局部更新不同字段组（status vs retryCount），验证无 Lost Update
        CountDownLatch partialGate = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> updateStatus = pool.submit(() -> {
                awaitQuietly(partialGate);
                recordMapper.update(new LambdaUpdateWrapper<PgTestRecordEntity>()
                        .eq(PgTestRecordEntity::getId, targetId)
                        .set(PgTestRecordEntity::getStatus, "DONE"));
            });
            Future<?> updateRetry = pool.submit(() -> {
                awaitQuietly(partialGate);
                recordMapper.update(new LambdaUpdateWrapper<PgTestRecordEntity>()
                        .eq(PgTestRecordEntity::getId, targetId)
                        .set(PgTestRecordEntity::getRetryCount, 5));
            });
            partialGate.countDown();
            updateStatus.get(10, TimeUnit.SECONDS);
            updateRetry.get(10, TimeUnit.SECONDS);
        }

        PgTestRecordEntity finalRow = recordMapper.selectById(targetId);
        assertEquals("DONE", finalRow.getStatus());
        assertEquals(5, finalRow.getRetryCount(), "局部更新不同列时绝不应发生全实体回写覆盖");
    }

    @Test
    @DisplayName("PostgreSQL FOR UPDATE 行锁阻塞第二事务直到首事务提交，保证串行递增无丢失")
    void selectForUpdate_serializesConcurrentWritersOnSameRow() throws Exception {
        UUID rowId = UuidV7Util.nextId();
        recordMapper.insert(buildRecord(rowId, "lock-row", "PENDING", 1));

        CountDownLatch tx1Locked = new CountDownLatch(1);
        CountDownLatch releaseTx1 = new CountDownLatch(1);

        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Integer> tx1 = pool.submit(() -> transactionalService.lockAndIncrementRetry(
                    rowId,
                    tx1Locked::countDown,
                    () -> awaitQuietly(releaseTx1)));

            assertTrue(tx1Locked.await(5, TimeUnit.SECONDS), "事务 1 应成功获取行锁");

            Future<Integer> tx2 = pool.submit(() -> transactionalService.lockAndIncrementRetry(rowId, null, null));

            // 事务 1 持锁期间，事务 2 必须处于阻塞等待状态
            Thread.sleep(150);
            assertTrue(!tx2.isDone(), "事务 1 未提交前，事务 2 必须被 FOR UPDATE 行锁阻塞");

            releaseTx1.countDown();
            int retry1 = tx1.get(10, TimeUnit.SECONDS);
            int retry2 = tx2.get(10, TimeUnit.SECONDS);

            assertEquals(1, retry1);
            assertEquals(2, retry2, "事务 2 拿到锁后应看到事务 1 提交的结果并串行递增至 2");
        }

        PgTestRecordEntity finalRow = recordMapper.selectById(rowId);
        assertEquals(2, finalRow.getRetryCount());
    }

    @Test
    @DisplayName("PostgreSQL FOR UPDATE SKIP LOCKED 支持双事务无阻塞并发领取不同待处理任务")
    void selectForUpdateSkipLocked_dispatchesDistinctRowsWithoutBlocking() throws Exception {
        UUID job1 = UuidV7Util.nextId();
        UUID job2 = UuidV7Util.nextId();
        recordMapper.insert(buildRecord(job1, "job-1", "PENDING", 20));
        recordMapper.insert(buildRecord(job2, "job-2", "PENDING", 10));

        CountDownLatch tx1Claimed = new CountDownLatch(1);
        CountDownLatch tx2Claimed = new CountDownLatch(1);

        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<UUID> worker1 = pool.submit(() -> transactionalService.claimNextPendingWithSkipLocked(
                    TENANT,
                    () -> {
                        tx1Claimed.countDown();
                        awaitQuietly(tx2Claimed);
                    }));

            assertTrue(tx1Claimed.await(5, TimeUnit.SECONDS), "Worker 1 应立即锁定优先级最高的任务");

            Future<UUID> worker2 = pool.submit(() -> transactionalService.claimNextPendingWithSkipLocked(
                    TENANT,
                    tx2Claimed::countDown));

            UUID claimedBy1 = worker1.get(10, TimeUnit.SECONDS);
            UUID claimedBy2 = worker2.get(10, TimeUnit.SECONDS);

            assertNotNull(claimedBy1);
            assertNotNull(claimedBy2);
            assertNotEquals(claimedBy1, claimedBy2, "SKIP LOCKED 必须让两个并发 Worker 领取到不同任务行");
            assertEquals(Set.of(job1, job2), Set.of(claimedBy1, claimedBy2));
        }
    }

    private PgTestRecordEntity buildRecord(UUID id, String title, String status, int priority) {
        PgTestRecordEntity entity = new PgTestRecordEntity();
        entity.setId(id);
        entity.setTenantId(TENANT);
        entity.setCreatedBy("tx-tester");
        entity.setTitle(title);
        entity.setStatus(status);
        entity.setPriority(priority);
        entity.setRetryCount(0);
        return entity;
    }

    private PgTestDetailEntity buildDetail(UUID id, UUID recordId, String note) {
        PgTestDetailEntity detail = new PgTestDetailEntity();
        detail.setId(id);
        detail.setRecordId(recordId);
        detail.setTenantId(TENANT);
        detail.setNote(note);
        return detail;
    }

    private void awaitQuietly(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Latch wait timed out");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting on latch", ex);
        }
    }
}
