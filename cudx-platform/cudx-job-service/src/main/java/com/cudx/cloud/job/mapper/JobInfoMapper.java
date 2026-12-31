package com.cudx.cloud.job.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.job.entity.JobInfoEntity;
import com.cudx.cloud.job.enums.JobExecutorType;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import com.cudx.cloud.job.dto.JobPlan;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * 定时任务定义数据访问层。
 */
@Mapper
public interface JobInfoMapper extends BaseMapper<JobInfoEntity> {

    /**
     * 使用 PostgreSQL 行级锁（{@code FOR UPDATE SKIP LOCKED}）与数据库权威时钟
     * {@code CURRENT_TIMESTAMP} 抢占未来一段时间内到期的运行中任务。
     * <p>
     * 必须在事务内调用，确保多实例调度中心并发扫描时不重复抢占同一任务，且不受各节点本地时钟漂移影响。
     *
     * @param preReadSeconds 预读时间窗口（秒）
     * @param limit          单次最大抢占条数
     * @return 已加锁的到期任务列表
     */
    @Select("""
            SELECT id, tenant_id, org_id, owner_user_id, job_code, job_name, job_group,
                   executor_type, service_name, handler_name, job_param,
                   schedule_type, schedule_conf, route_strategy, block_strategy, misfire_strategy,
                   timeout_seconds, retry_count, alarm_user_ids, status, schedule_version,
                   last_trigger_time, next_trigger_time, remark,
                   created_by, created_at, updated_by, updated_at, deleted
            FROM job_center.job_info
            WHERE deleted = FALSE
              AND status = 1
              AND next_trigger_time IS NOT NULL
              AND next_trigger_time <= CURRENT_TIMESTAMP + make_interval(secs => #{preReadSeconds})
            ORDER BY next_trigger_time ASC
            LIMIT #{limit}
            FOR UPDATE SKIP LOCKED
            """)
    List<JobInfoEntity> lockDueJobs(@Param("preReadSeconds") int preReadSeconds, @Param("limit") int limit);

    /**
     * 按主键对任务定义行加排他锁（{@code FOR UPDATE}），作为暂停与派发认领的唯一原子裁决点。
     *
     * @param id 任务主键 ID
     * @return 已加锁的任务实体，不存在或已删除返回 {@code null}
     */
    @Select("""
            SELECT id, tenant_id, org_id, owner_user_id, job_code, job_name, job_group,
                   executor_type, service_name, handler_name, job_param,
                   schedule_type, schedule_conf, route_strategy, block_strategy, misfire_strategy,
                   timeout_seconds, retry_count, alarm_user_ids, status, schedule_version,
                   last_trigger_time, next_trigger_time, remark,
                   created_by, created_at, updated_by, updated_at, deleted
            FROM job_center.job_info
            WHERE id = #{id}
              AND deleted = FALSE
            FOR UPDATE
            """)
    JobInfoEntity lockByIdForUpdate(@Param("id") UUID id);

    /**
     * 获取数据库当前权威时间戳，用于多实例调度计算统一时钟基准。
     *
     * @return 数据库当前时间
     */
    @Select("SELECT CURRENT_TIMESTAMP")
    OffsetDateTime selectDbNow();

    /**
     * 查询距离下一次最早到期任务的剩余秒数（基于数据库权威时钟），用于空闲期自适应休眠计算。
     *
     * @return 剩余秒数；无运行中任务时返回 {@code null}
     */
    @Select("""
            SELECT CAST(EXTRACT(EPOCH FROM (MIN(next_trigger_time) - CURRENT_TIMESTAMP)) AS BIGINT)
            FROM job_center.job_info
            WHERE deleted = FALSE
              AND status = 1
              AND next_trigger_time IS NOT NULL
            """)
    Long selectSecondsUntilNextTrigger();

    /**
     * 与调度游标更新共用事务。
     *
     * @param plan 预读计划
     */
    @Insert("""
            INSERT INTO job_center.job_plan (id, tenant_id, job_id, schedule_version, executor_type, due_time, source_log_id)
            VALUES (#{id}, #{tenantId}, #{jobId}, #{scheduleVersion}, #{executorType}, #{dueTime}, #{sourceLogId})
            """)
    void insertPlan(JobPlan plan);

    /**
     * 扫描到期未消费的计划，本地时间轮和恢复扫描共享消费条件。
     *
     * @param limit 每个派发线程池的批次上限
     * @return 待恢复计划
     */
    default List<JobPlan> duePlans(int limit) {
        return selectDuePlans(limit, JobExecutorType.HTTP.name());
    }

    /**
     * 与派发线程池的分流条件保持一致，避免单类积压占满其他池的恢复名额。
     *
     * @param limit 每个派发线程池的批次上限
     * @param httpType 同步请求执行器类型
     * @return 各池最早到期的计划
     */
    @Select("""
            WITH due AS NOT MATERIALIZED (
                SELECT id, tenant_id, job_id, schedule_version, executor_type, due_time, source_log_id
                FROM job_center.job_plan WHERE due_time <= CURRENT_TIMESTAMP
            )
            (SELECT id, tenant_id, job_id, schedule_version, executor_type, due_time, source_log_id
             FROM due WHERE source_log_id IS NULL AND upper(executor_type) IS DISTINCT FROM #{httpType}
             ORDER BY due_time, id LIMIT #{limit})
            UNION ALL
            (SELECT id, tenant_id, job_id, schedule_version, executor_type, due_time, source_log_id
             FROM due WHERE source_log_id IS NULL AND upper(executor_type) = #{httpType}
             ORDER BY due_time, id LIMIT #{limit})
            UNION ALL
            (SELECT id, tenant_id, job_id, schedule_version, executor_type, due_time, source_log_id
             FROM due WHERE source_log_id IS NOT NULL
             ORDER BY due_time, id LIMIT #{limit})
            """)
    List<JobPlan> selectDuePlans(@Param("limit") int limit, @Param("httpType") String httpType);

    /**
     * 在插入派发日志的同一事务内消费，回滚时计划随之恢复。
     *
     * @param plan 待消费计划
     * @return 实际消费数量
     */
    @Delete("""
            DELETE FROM job_center.job_plan
            WHERE id = #{id} AND tenant_id = #{tenantId} AND job_id = #{jobId}
              AND due_time <= CURRENT_TIMESTAMP
            """)
    int consumePlan(JobPlan plan);
}
