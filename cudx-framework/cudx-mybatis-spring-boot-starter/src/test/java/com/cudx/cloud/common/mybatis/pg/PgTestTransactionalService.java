package com.cudx.cloud.common.mybatis.pg;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.util.UUID;

/**
 * 事务回滚与行锁测试专用 Spring Service，验证真实 PostgreSQL 事务边界与传播行为。
 */
@Service
public class PgTestTransactionalService {

    private final PgTestRecordMapper recordMapper;
    private final PgTestDetailMapper detailMapper;

    /**
     * 构造事务测试服务。
     *
     * @param recordMapper 主表 Mapper
     * @param detailMapper 明细表 Mapper
     */
    public PgTestTransactionalService(PgTestRecordMapper recordMapper, PgTestDetailMapper detailMapper) {
        this.recordMapper = recordMapper;
        this.detailMapper = detailMapper;
    }

    /**
     * 在单个事务内同时写入主表与明细表后抛出非受检异常，验证全量原子回滚。
     *
     * @param record 主记录实体
     * @param detail 明细记录实体
     */
    @Transactional(rollbackFor = Exception.class)
    public void insertPairAndThrowRuntime(PgTestRecordEntity record, PgTestDetailEntity detail) {
        recordMapper.insert(record);
        detailMapper.insert(detail);
        throw new IllegalStateException("Simulated runtime failure after dual-table insert");
    }

    /**
     * 在单个事务内写入主表与明细表后抛出受检异常 {@link IOException}，验证 {@code rollbackFor = Exception.class} 生效。
     *
     * @param record 主记录实体
     * @param detail 明细记录实体
     * @throws IOException 模拟的受检异常
     */
    @Transactional(rollbackFor = Exception.class)
    public void insertPairAndThrowChecked(PgTestRecordEntity record, PgTestDetailEntity detail) throws IOException {
        recordMapper.insert(record);
        detailMapper.insert(detail);
        throw new IOException("Simulated checked IO failure after dual-table insert");
    }

    /**
     * 使用 {@link Propagation#REQUIRES_NEW} 在独立事务中提交明细记录，供外层事务回滚对比验证。
     *
     * @param detail 明细记录实体
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public void insertDetailInRequiresNew(PgTestDetailEntity detail) {
        detailMapper.insert(detail);
    }

    /**
     * 外层事务先写入主表，调用独立新事务写入明细后主动回滚，验证外层回滚不影响独立子事务。
     *
     * @param self   Spring 代理自身（确保 {@code REQUIRES_NEW} 切面生效）
     * @param record 主记录实体
     * @param detail 明细记录实体
     */
    @Transactional(rollbackFor = Exception.class)
    public void insertMainAndRequiresNewDetailThenFail(
            PgTestTransactionalService self,
            PgTestRecordEntity record,
            PgTestDetailEntity detail) {
        recordMapper.insert(record);
        self.insertDetailInRequiresNew(detail);
        throw new IllegalStateException("Outer transaction rollback after REQUIRES_NEW commit");
    }

    /**
     * 在事务内使用 {@code FOR UPDATE} 锁定指定记录并递增 {@code retry_count}，期间回调钩子通知并发测试线程。
     *
     * @param recordId  目标记录主键
     * @param onLocked  拿到行锁后的回调钩子（可空）
     * @param holdUntil 释放锁前的阻塞等待钩子（可空）
     * @return 更新后的重试次数
     */
    @Transactional(rollbackFor = Exception.class)
    public int lockAndIncrementRetry(UUID recordId, Runnable onLocked, Runnable holdUntil) {
        PgTestRecordEntity locked = recordMapper.selectByIdForUpdate(recordId);
        if (onLocked != null) {
            onLocked.run();
        }
        if (holdUntil != null) {
            holdUntil.run();
        }
        int nextRetry = (locked.getRetryCount() == null ? 0 : locked.getRetryCount()) + 1;
        recordMapper.update(new LambdaUpdateWrapper<PgTestRecordEntity>()
                .eq(PgTestRecordEntity::getId, recordId)
                .set(PgTestRecordEntity::getRetryCount, nextRetry));
        return nextRetry;
    }

    /**
     * 在事务内使用 {@code FOR UPDATE SKIP LOCKED} 领取一条待处理任务并标记为 {@code CLAIMED}。
     *
     * @param tenantId  租户 ID
     * @param onClaimed 领取并加锁后触发的回调钩子（用于制造两事务并发持锁窗口）
     * @return 领取到的记录主键（无可用任务时返回 {@code null}）
     */
    @Transactional(rollbackFor = Exception.class)
    public UUID claimNextPendingWithSkipLocked(String tenantId, Runnable onClaimed) {
        PgTestRecordEntity claimed = recordMapper.lockNextPendingSkipLocked(tenantId);
        if (claimed == null) {
            return null;
        }
        if (onClaimed != null) {
            onClaimed.run();
        }
        recordMapper.update(new LambdaUpdateWrapper<PgTestRecordEntity>()
                .eq(PgTestRecordEntity::getId, claimed.getId())
                .set(PgTestRecordEntity::getStatus, "CLAIMED"));
        return claimed.getId();
    }
}
