package com.cudx.cloud.job.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 调度中心守护巡检任务轻量互斥锁数据访问层。
 */
@Mapper
public interface JobSchedulerLockMapper {

    /**
     * 尝试抢占指定名称的租约锁（基于数据库权威时钟判断过期，避免多实例时钟漂移）。
     *
     * @param lockName     锁名称
     * @param leaseSeconds 租约时长（秒）
     * @param lockedBy     当前实例标识
     * @return 影响行数（1 表示抢锁成功，0 表示已被其他实例持有）
     */
    @Insert("""
            INSERT INTO job_center.job_scheduler_lock (lock_name, locked_until, locked_by)
            VALUES (#{lockName}, CURRENT_TIMESTAMP + make_interval(secs => #{leaseSeconds}), #{lockedBy})
            ON CONFLICT (lock_name) DO UPDATE
            SET locked_until = EXCLUDED.locked_until,
                locked_by = EXCLUDED.locked_by
            WHERE job_center.job_scheduler_lock.locked_until < CURRENT_TIMESTAMP
               OR job_center.job_scheduler_lock.locked_by = EXCLUDED.locked_by
            """)
    int tryAcquire(
            @Param("lockName") String lockName,
            @Param("leaseSeconds") long leaseSeconds,
            @Param("lockedBy") String lockedBy
    );
}
