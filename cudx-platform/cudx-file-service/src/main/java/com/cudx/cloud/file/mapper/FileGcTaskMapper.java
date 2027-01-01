package com.cudx.cloud.file.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.file.entity.FileGcTaskEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.UUID;

/**
 * 底层存储对象清理补偿任务 Mapper。
 */
@Mapper
public interface FileGcTaskMapper extends BaseMapper<FileGcTaskEntity> {

    /**
     * 使用 {@code FOR UPDATE SKIP LOCKED} 认领到期可执行的 {@code PENDING} 任务，
     * 或因实例宕机/重启导致租约已过期的 {@code PROCESSING} 任务。
     *
     * @param limit 单次最大认领条数
     * @return 已加行锁的清理任务列表
     */
    @Select("""
            SELECT id, bucket_name, object_key, status, retry_count, next_retry_at,
                   lease_owner, lease_until, last_error, created_at, updated_at
            FROM file_storage.file_gc_task
            WHERE (status = 'PENDING' AND next_retry_at <= CURRENT_TIMESTAMP)
               OR (status = 'PROCESSING' AND lease_until IS NOT NULL AND lease_until <= CURRENT_TIMESTAMP)
            ORDER BY next_retry_at ASC, created_at ASC
            LIMIT #{limit}
            FOR UPDATE SKIP LOCKED
            """)
    List<FileGcTaskEntity> lockDueOrExpiredTasks(@Param("limit") int limit);

    /**
     * 等待对象锁后重新核验认领凭据，持有任务行锁直至执行事务结束。
     * @param id 任务编号
     * @param owner 本轮认领凭据
     * @return 仍持有有效租约的任务编号，失效时为空
     */
    @Select("""
            SELECT id FROM file_storage.file_gc_task
            WHERE id = #{id} AND status = 'PROCESSING' AND lease_owner = #{owner}
              AND lease_until > clock_timestamp()
            FOR UPDATE
            """)
    UUID lockActiveLease(@Param("id") UUID id, @Param("owner") String owner);
}
