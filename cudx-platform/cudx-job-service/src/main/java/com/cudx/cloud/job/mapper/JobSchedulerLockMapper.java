package com.cudx.cloud.job.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.OffsetDateTime;

/**
 * 调度中心守护巡检任务轻量互斥锁数据访问层。
 */
@Mapper
public interface JobSchedulerLockMapper {

    /**
     * 尝试抢占指定名称的租约锁（若锁不存在或已过期则抢占成功）。
     *
     * @param lockName    锁名称
     * @param lockedUntil 租约到期时间
     * @param lockedBy    当前实例标识
     * @param now         当前时间
     * @return 影响行数（1 表示抢锁成功，0 表示已被其他实例持有）
     */
    @Insert("""
            INSERT INTO job_center.job_scheduler_lock (lock_name, locked_until, locked_by)
            VALUES (#{lockName}, #{lockedUntil}, #{lockedBy})
            ON CONFLICT (lock_name) DO UPDATE
            SET locked_until = EXCLUDED.locked_until,
                locked_by = EXCLUDED.locked_by
            WHERE job_center.job_scheduler_lock.locked_until < #{now}
               OR job_center.job_scheduler_lock.locked_by = EXCLUDED.locked_by
            """)
    int tryAcquire(
            @Param("lockName") String lockName,
            @Param("lockedUntil") OffsetDateTime lockedUntil,
            @Param("lockedBy") String lockedBy,
            @Param("now") OffsetDateTime now
    );
}
