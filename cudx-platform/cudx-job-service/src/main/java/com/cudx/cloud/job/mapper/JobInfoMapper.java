package com.cudx.cloud.job.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.job.entity.JobInfoEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * 定时任务定义数据访问层。
 */
@Mapper
public interface JobInfoMapper extends BaseMapper<JobInfoEntity> {

    /**
     * 使用 PostgreSQL 行级锁（{@code FOR UPDATE SKIP LOCKED}）抢占未来一段时间内到期的运行中任务。
     * <p>
     * 必须在事务内调用，确保多实例调度中心并发扫描时不重复抢占同一任务。
     *
     * @param deadline 预读截止时间
     * @param limit    单次最大抢占条数
     * @return 已加锁的到期任务列表
     */
    @Select("""
            SELECT id, tenant_id, org_id, owner_user_id, job_code, job_name, job_group,
                   executor_type, service_name, handler_name, job_param,
                   schedule_type, schedule_conf, route_strategy, block_strategy, misfire_strategy,
                   timeout_seconds, retry_count, alarm_user_ids, status,
                   last_trigger_time, next_trigger_time, remark,
                   created_by, created_at, updated_by, updated_at, deleted
            FROM job_center.job_info
            WHERE deleted = FALSE
              AND status = 1
              AND next_trigger_time IS NOT NULL
              AND next_trigger_time <= #{deadline}
            ORDER BY next_trigger_time ASC
            LIMIT #{limit}
            FOR UPDATE SKIP LOCKED
            """)
    List<JobInfoEntity> lockDueJobs(@Param("deadline") OffsetDateTime deadline, @Param("limit") int limit);
}
