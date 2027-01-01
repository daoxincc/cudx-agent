package com.cudx.cloud.file.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.file.entity.FileGcTaskEntity;
import com.cudx.cloud.file.entity.FileObjectEntity;
import com.cudx.cloud.file.enums.FileGcTaskStatus;
import com.cudx.cloud.file.mapper.FileGcTaskMapper;
import com.cudx.cloud.file.mapper.FileObjectMapper;
import io.minio.MinioClient;
import io.minio.RemoveObjectArgs;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * 对象存储延迟物理清理与多实例可恢复补偿调度器（FILE-01）。
 * <p>
 * 基于 PostgreSQL {@code FOR UPDATE SKIP LOCKED} 认领到期任务及租约过期任务（重启恢复），
 * 并在执行远程对象删除前持对象键事务锁二次核对活跃引用计数，彻底消除秒传竞态与远程删除失败静默丢漏。
 */
@Slf4j
@Component
public class FileGcScheduler {

    private static final int BATCH_SIZE = 20;
    private static final int MAX_RETRIES = 8;
    private static final long LEASE_SECONDS = 300L;

    private final MinioClient minioClient;
    private final FileObjectMapper fileObjectMapper;
    private final FileGcTaskMapper gcTaskMapper;
    private final TransactionTemplate transactionTemplate;

    /**
     * 构造对象存储 GC 补偿调度器。
     *
     * @param minioClient         内部对象存储客户端
     * @param fileObjectMapper    文件元数据 Mapper
     * @param gcTaskMapper        GC 任务队列 Mapper
     * @param transactionTemplate 编程式事务模板
     */
    public FileGcScheduler(
            @Qualifier("minioClient") MinioClient minioClient,
            FileObjectMapper fileObjectMapper,
            FileGcTaskMapper gcTaskMapper,
            TransactionTemplate transactionTemplate
    ) {
        this.minioClient = minioClient;
        this.fileObjectMapper = fileObjectMapper;
        this.gcTaskMapper = gcTaskMapper;
        // 提交回调期间原事务资源仍绑定在线程上，认领、执行及失败补偿必须分别独立提交。
        this.transactionTemplate = new TransactionTemplate(transactionTemplate.getTransactionManager(), transactionTemplate);
        this.transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * 定时扫描到期及租约过期的 GC 任务并执行物理对象清理。
     */
    @Scheduled(fixedDelayString = "${cudx.file.gc-scan-interval-ms:30000}")
    public void sweepDueTasks() {
        List<FileGcTaskEntity> claimed = claimBatch();
        for (FileGcTaskEntity task : claimed) {
            executeClaimedTask(task);
        }
    }

    /**
     * 事务提交后立即尝试认领并执行指定 GC 任务（失败则留待定时补偿重试）。
     *
     * @param taskId GC 任务主键
     */
    public void tryExecuteImmediately(UUID taskId) {
        if (taskId == null) {
            return;
        }
        FileGcTaskEntity claimed = transactionTemplate.execute(status -> {
            OffsetDateTime now = OffsetDateTime.now();
            int updated = gcTaskMapper.update(new LambdaUpdateWrapper<FileGcTaskEntity>()
                    .eq(FileGcTaskEntity::getId, taskId)
                    .eq(FileGcTaskEntity::getStatus, FileGcTaskStatus.PENDING.name())
                    // 重复提交回调必须遵守与定时扫描相同的数据库退避时间。
                    .apply("next_retry_at <= CURRENT_TIMESTAMP")
                    .set(FileGcTaskEntity::getStatus, FileGcTaskStatus.PROCESSING.name())
                    .set(FileGcTaskEntity::getLeaseOwner, "file-gc-" + UUID.randomUUID())
                    .set(FileGcTaskEntity::getLeaseUntil, now.plusSeconds(LEASE_SECONDS))
                    .set(FileGcTaskEntity::getUpdatedAt, now));
            return updated > 0 ? gcTaskMapper.selectById(taskId) : null;
        });
        if (claimed != null) {
            executeClaimedTask(claimed);
        }
    }

    /**
     * 按批认领到期任务，每轮生成独立凭据以区分同一节点的前后两次认领。
     * @return 已提交认领的任务
     */
    List<FileGcTaskEntity> claimBatch() {
        List<FileGcTaskEntity> claimed = transactionTemplate.execute(status -> {
            List<FileGcTaskEntity> due = gcTaskMapper.lockDueOrExpiredTasks(BATCH_SIZE);
            if (due == null || due.isEmpty()) {
                return List.of();
            }
            OffsetDateTime now = OffsetDateTime.now();
            OffsetDateTime leaseUntil = now.plusSeconds(LEASE_SECONDS);
            String owner = "file-gc-" + UUID.randomUUID();
            for (FileGcTaskEntity item : due) {
                gcTaskMapper.update(new LambdaUpdateWrapper<FileGcTaskEntity>()
                        .eq(FileGcTaskEntity::getId, item.getId())
                        .set(FileGcTaskEntity::getStatus, FileGcTaskStatus.PROCESSING.name())
                        .set(FileGcTaskEntity::getLeaseOwner, owner)
                        .set(FileGcTaskEntity::getLeaseUntil, leaseUntil)
                        .set(FileGcTaskEntity::getUpdatedAt, now));
                item.setStatus(FileGcTaskStatus.PROCESSING.name());
                item.setLeaseOwner(owner);
                item.setLeaseUntil(leaseUntil);
            }
            return due;
        });
        return claimed != null ? claimed : List.of();
    }

    /**
     * 执行本轮仍持有租约的任务。
     * @param task 认领时的任务快照
     */
    void executeClaimedTask(FileGcTaskEntity task) {
        try {
            // 在对象键排他锁事务内二次确认无活跃引用后再物理删除，防止并发秒传刚写入新引用
            Boolean removed = transactionTemplate.execute(status -> {
                fileObjectMapper.lockObjectKeyExclusive(task.getBucketName(), task.getObjectKey());
                // 批次排队或等待对象锁期间可能已被接管，核验后锁住任务行，避免删除过程中再次认领。
                if (gcTaskMapper.lockActiveLease(task.getId(), task.getLeaseOwner()) == null) {
                    return false;
                }
                Long activeRefCount = fileObjectMapper.selectCount(
                        new LambdaQueryWrapper<FileObjectEntity>()
                                .eq(FileObjectEntity::getBucketName, task.getBucketName())
                                .eq(FileObjectEntity::getObjectKey, task.getObjectKey())
                                .eq(FileObjectEntity::getDeleted, false)
                );
                if (activeRefCount != null && activeRefCount > 0L) {
                    markTaskDone(task);
                    return false;
                }
                try {
                    minioClient.removeObject(
                            RemoveObjectArgs.builder()
                                    .bucket(task.getBucketName())
                                    .object(task.getObjectKey())
                                    .build()
                    );
                } catch (Exception ex) {
                    throw new IllegalStateException("removeObject failed: " + ex.getMessage(), ex);
                }
                markTaskDone(task);
                return true;
            });
            if (Boolean.TRUE.equals(removed)) {
                log.debug("已通过延迟 GC 任务清理物理对象：id={}，key={}", task.getId(), task.getObjectKey());
            }
        } catch (Exception ex) {
            transactionTemplate.executeWithoutResult(status -> markTaskRetryOrFailed(task, ex.getMessage()));
            log.warn("对象存储 GC 任务执行失败，已安排退避重试：id={}，key={}，err={}",
                    task.getId(), task.getObjectKey(), ex.getMessage());
        }
    }

    /**
     * 将 GC 任务状态更新为已完成并释放租约与错误记录。
     *
     * @param task 已锁定的任务快照
     */
    private void markTaskDone(FileGcTaskEntity task) {
        OffsetDateTime now = OffsetDateTime.now();
        gcTaskMapper.update(ownedTask(task)
                .set(FileGcTaskEntity::getLeaseOwner, null)
                .set(FileGcTaskEntity::getStatus, FileGcTaskStatus.DONE.name())
                .set(FileGcTaskEntity::getLeaseUntil, null)
                .set(FileGcTaskEntity::getLastError, null)
                .set(FileGcTaskEntity::getUpdatedAt, now));
    }

    /**
     * 按指数退避策略推进 GC 任务重试计数与下次调度时间，超过最大重试次数后标记为失败终态。
     *
     * @param task     GC 任务实体
     * @param errorMsg 本次执行失败原因
     */
    private void markTaskRetryOrFailed(FileGcTaskEntity task, String errorMsg) {
        // 指数退避上限 1 小时（15s * 2^retry），避免对象存储短时故障期间高频打满重试队列
        int nextRetry = (task.getRetryCount() != null ? task.getRetryCount() : 0) + 1;
        OffsetDateTime now = OffsetDateTime.now();
        boolean exceeded = nextRetry >= MAX_RETRIES;
        long backoffSec = Math.min(3600L, 15L * (1L << Math.min(nextRetry, 8)));
        String truncatedErr = errorMsg != null && errorMsg.length() > 1000
                ? errorMsg.substring(0, 1000) : errorMsg;
        gcTaskMapper.update(ownedTask(task)
                .set(FileGcTaskEntity::getLeaseOwner, null)
                .set(FileGcTaskEntity::getStatus, (exceeded ? FileGcTaskStatus.FAILED : FileGcTaskStatus.PENDING).name())
                .set(FileGcTaskEntity::getRetryCount, nextRetry)
                .set(FileGcTaskEntity::getNextRetryAt, now.plusSeconds(backoffSec))
                .set(FileGcTaskEntity::getLeaseUntil, null)
                .set(FileGcTaskEntity::getLastError, truncatedErr)
                .set(FileGcTaskEntity::getUpdatedAt, now));
    }

    /**
     * 仅允许本轮认领者完成任务或记录重试，防止旧回调覆盖接管后的结果。
     * @param task 认领时的任务快照
     * @return 限制任务状态与租约归属的更新条件
     */
    private LambdaUpdateWrapper<FileGcTaskEntity> ownedTask(FileGcTaskEntity task) {
        return new LambdaUpdateWrapper<FileGcTaskEntity>()
                .eq(FileGcTaskEntity::getId, task.getId())
                .eq(FileGcTaskEntity::getStatus, FileGcTaskStatus.PROCESSING.name())
                .eq(FileGcTaskEntity::getLeaseOwner, task.getLeaseOwner());
    }
}
