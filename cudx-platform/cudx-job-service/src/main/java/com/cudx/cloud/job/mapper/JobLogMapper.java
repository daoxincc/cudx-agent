package com.cudx.cloud.job.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.job.entity.JobLogEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Insert;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 定时任务执行日志数据访问层。
 */
@Mapper
public interface JobLogMapper extends BaseMapper<JobLogEntity> {

    /**
     * 使用数据库权威时钟与 {@code FOR UPDATE OF l SKIP LOCKED} 行级锁并发认领已超时的执行日志。
     * <p>
     * 必须在事务内调用，多实例巡检时天然无锁竞争分摊处理，无需依赖全局互斥锁表。
     *
     * @return 已加锁的超时日志列表
     */
    @Select("""
            SELECT l.id, l.tenant_id, l.job_id, l.job_code, l.job_name, l.trigger_type,
                   l.trigger_user_id, l.trace_id, l.executor_address, l.handler_name, l.job_param,
                   l.shard_index, l.shard_total, l.retry_attempt, l.schedule_version, l.timeout_seconds, l.trigger_time, l.trigger_status,
                   l.trigger_msg, l.handle_start_time, l.handle_end_time, l.duration_ms,
                   l.handle_status, l.handle_msg, l.created_at
            FROM job_center.job_log l
            LEFT JOIN job_center.job_info j ON j.id = l.job_id
            WHERE l.handle_status IN ('WAITING', 'RUNNING')
              AND COALESCE(l.handle_start_time, l.trigger_time) < CURRENT_TIMESTAMP - INTERVAL '15 seconds'
                  - make_interval(secs => GREATEST(COALESCE(l.timeout_seconds, j.timeout_seconds, 60), 10))
            ORDER BY l.trigger_time ASC
            LIMIT 100
            FOR UPDATE OF l SKIP LOCKED
            """)
    List<JobLogEntity> lockTimedOutLogs();

    /**
     * 认领滞留超过阈值仍处于 {@code PENDING} 或 {@code DISPATCHING} 状态的未确认日志（例如认领日志已提交但发 HTTP 前调度进程宕机）。
     *
     * @param staleSeconds 判定为滞留的秒数阈值
     * @return 已加锁的滞留日志列表
     */
    @Select("""
            SELECT id, tenant_id, job_id, job_code, job_name, trigger_type,
                   trigger_user_id, trace_id, executor_address, handler_name, job_param,
                   shard_index, shard_total, retry_attempt, schedule_version, timeout_seconds, trigger_time, trigger_status,
                   trigger_msg, handle_start_time, handle_end_time, duration_ms,
                   handle_status, handle_msg, created_at
            FROM job_center.job_log
            WHERE trigger_status IN ('PENDING', 'DISPATCHING')
              AND trigger_time + make_interval(secs => #{staleSeconds}) < CURRENT_TIMESTAMP
              -- 同步 HTTP 的执行地址与处理器快照一致，回执包含完整的执行时间。
              AND (executor_address IS DISTINCT FROM handler_name OR executor_address IS NULL
                   OR COALESCE(handle_start_time, trigger_time) + make_interval(secs => COALESCE(timeout_seconds, 60))
                      + INTERVAL '15 seconds' < CURRENT_TIMESTAMP)
            ORDER BY trigger_time ASC
            LIMIT 100
            FOR UPDATE SKIP LOCKED
            """)
    List<JobLogEntity> lockStaleDispatchingLogs(@Param("staleSeconds") int staleSeconds);

    /**
     * 仅处理明确未投递的执行器故障。更新失败终态和创建重试计划必须同时成功。
     *
     * @param entry 失败的执行记录
     * @param planId 重试计划编号
     * @param delaySeconds 延迟秒数
     * @return 成功创建的重试计划数
     */
    @Insert("""
            WITH failed AS (
                UPDATE job_center.job_log l
                   SET trigger_status = 'FAILED', trigger_msg = #{entry.triggerMsg},
                       handle_status = 'FAILED', handle_msg = #{entry.handleMsg},
                       handle_end_time = CURRENT_TIMESTAMP, duration_ms = 0
                  FROM job_center.job_info j
                 WHERE l.id = #{entry.id} AND l.job_id = j.id AND l.tenant_id = j.tenant_id
                   AND l.handle_status = 'WAITING' AND l.trigger_status IN ('PENDING', 'DISPATCHING')
                   AND j.deleted = FALSE AND j.schedule_version = l.schedule_version
                   AND l.retry_attempt < j.retry_count
                RETURNING l.id, l.job_id, l.tenant_id, l.schedule_version, j.executor_type
            )
            INSERT INTO job_center.job_plan
                (id, tenant_id, job_id, schedule_version, executor_type, due_time, source_log_id)
            SELECT #{planId}, tenant_id, job_id, schedule_version, executor_type,
                   CURRENT_TIMESTAMP + make_interval(secs => #{delaySeconds}), id FROM failed
            """)
    int retryUndelivered(@Param("entry") JobLogEntity entry, @Param("planId") UUID planId,
                         @Param("delaySeconds") long delaySeconds);
}
