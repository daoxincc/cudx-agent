package com.cudx.cloud.audit.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.audit.entity.AuditAgentTraceEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.util.List;

/**
 * Agent 全链路审计轨迹 MyBatis-Plus Mapper 接口。
 */
@Mapper
public interface AuditAgentTraceMapper extends BaseMapper<AuditAgentTraceEntity> {

    /**
     * 分组统计结果条目。
     *
     * @param bucketKey 分组维度值
     * @param cnt       对应记录数
     */
    record CountBucket(String bucketKey, Long cnt) {}

    /**
     * 获取 Agent 轨迹审计哈希链的事务级咨询锁（事务提交或回滚时自动释放）。
     *
     * @param lockKey 全局锁键值
     * @return 空结果
     */
    @Select("SELECT pg_advisory_xact_lock(#{lockKey})")
    String acquireChainLock(@Param("lockKey") long lockKey);

    /**
     * 统计指定租户 Agent 轨迹累计 Token 消耗总量。
     *
     * @param tenantId 租户 ID
     * @return Token 消耗总量
     */
    @Select("SELECT COALESCE(SUM(total_tokens), 0) FROM audit_center.audit_agent_trace WHERE tenant_id = #{tenantId}")
    Long sumTotalTokens(@Param("tenantId") String tenantId);

    /**
     * 统计指定租户 Agent 轨迹累计估算费用。
     *
     * @param tenantId 租户 ID
     * @return 累计估算费用
     */
    @Select("SELECT COALESCE(SUM(estimated_cost), 0) FROM audit_center.audit_agent_trace WHERE tenant_id = #{tenantId}")
    BigDecimal sumEstimatedCost(@Param("tenantId") String tenantId);

    /**
     * 按步骤类型统计指定租户 Agent 轨迹分布（按数量降序）。
     *
     * @param tenantId 租户 ID
     * @return 步骤类型分布列表
     */
    @Select("""
            SELECT step_type AS bucket_key, COUNT(*) AS cnt
            FROM audit_center.audit_agent_trace
            WHERE tenant_id = #{tenantId}
            GROUP BY step_type
            ORDER BY cnt DESC
            """)
    List<CountBucket> countGroupByStepType(@Param("tenantId") String tenantId);

    /**
     * 按风险等级统计指定租户 Agent 轨迹分布。
     *
     * @param tenantId 租户 ID
     * @return 风险等级分布列表
     */
    @Select("""
            SELECT risk_level AS bucket_key, COUNT(*) AS cnt
            FROM audit_center.audit_agent_trace
            WHERE tenant_id = #{tenantId}
            GROUP BY risk_level
            """)
    List<CountBucket> countGroupByRiskLevel(@Param("tenantId") String tenantId);

    /**
     * 统计指定租户下指定会话累计 Token 消耗总量。
     *
     * @param tenantId  租户 ID
     * @param sessionId 会话 ID
     * @return 会话累计 Token 消耗量
     */
    @Select("SELECT COALESCE(SUM(total_tokens), 0) FROM audit_center.audit_agent_trace WHERE tenant_id = #{tenantId} AND session_id = #{sessionId}")
    Long sumSessionTokens(@Param("tenantId") String tenantId, @Param("sessionId") String sessionId);
}
