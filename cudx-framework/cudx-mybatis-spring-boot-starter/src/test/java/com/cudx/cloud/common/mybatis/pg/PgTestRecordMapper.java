package com.cudx.cloud.common.mybatis.pg;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.UUID;

/**
 * 集成测试主表 Mapper，包含行锁与 JSONB 原生 SQL 校验查询。
 */
@Mapper
public interface PgTestRecordMapper extends BaseMapper<PgTestRecordEntity> {

    /**
     * 使用 PostgreSQL {@code FOR UPDATE} 锁定指定主键行，用于验证双事务行锁阻塞与串行化。
     *
     * @param id 记录主键 UUID
     * @return 加锁后的实体行
     */
    @Select("SELECT id, tenant_id, org_id, created_by, title, status, priority, retry_count, payload, created_at, updated_at "
            + "FROM cudx_tc_suite.pg_test_record WHERE id = #{id,jdbcType=OTHER} FOR UPDATE")
    PgTestRecordEntity selectByIdForUpdate(@Param("id") UUID id);

    /**
     * 使用 PostgreSQL {@code FOR UPDATE SKIP LOCKED} 领取下一条待处理任务，跳过已被其他事务锁定的行。
     *
     * @param tenantId 租户 ID
     * @return 领取到的单条待处理记录（无可用记录时返回 {@code null}）
     */
    @Select("SELECT id, tenant_id, org_id, created_by, title, status, priority, retry_count, payload, created_at, updated_at "
            + "FROM cudx_tc_suite.pg_test_record "
            + "WHERE tenant_id = #{tenantId} AND status = 'PENDING' "
            + "ORDER BY priority DESC, id ASC "
            + "FOR UPDATE SKIP LOCKED LIMIT 1")
    PgTestRecordEntity lockNextPendingSkipLocked(@Param("tenantId") String tenantId);

    /**
     * 按 PostgreSQL 原生 JSONB 操作符（{@code @>} 与 {@code ->>}）查询记录，验证列存储类型确为 {@code jsonb}。
     *
     * @param tenantId 租户 ID
     * @param env      JSONB 中 {@code env} 键期望值
     * @param contains JSONB 包含子集表达式字符串
     * @return 命中的记录列表
     */
    @Select("SELECT id, tenant_id, org_id, created_by, title, status, priority, retry_count, payload, created_at, updated_at "
            + "FROM cudx_tc_suite.pg_test_record "
            + "WHERE tenant_id = #{tenantId} "
            + "AND payload->>'env' = #{env} "
            + "AND payload @> CAST(#{contains} AS jsonb) "
            + "ORDER BY id ASC")
    List<PgTestRecordEntity> selectByJsonbCondition(
            @Param("tenantId") String tenantId,
            @Param("env") String env,
            @Param("contains") String contains);
}
