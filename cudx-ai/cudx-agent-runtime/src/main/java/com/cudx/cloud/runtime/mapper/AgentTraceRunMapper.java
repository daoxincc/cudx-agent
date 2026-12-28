package com.cudx.cloud.runtime.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.runtime.entity.AgentTraceRunEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Agent 全链路运行轨迹汇总表 Mapper。
 */
@Mapper
public interface AgentTraceRunMapper extends BaseMapper<AgentTraceRunEntity> {

    /**
     * 轨迹聚合指标与趋势查询参数（含租户与五级数据权限边界条件）。
     *
     * @param tenantId      租户 ID
     * @param startTime     统计起始时间（含）
     * @param endTime       统计截止时间（含）
     * @param agentCode     可选 Agent 编码过滤
     * @param bucket        时间聚合粒度（{@code hour} 或 {@code day}）
     * @param dataScopeAll  是否允许访问全租户组织数据
     * @param allowedOrgIds 允许访问的组织 ID 集合（仅非 ALL 且非 SELF 时生效）
     * @param userId        当前用户 ID
     * @param activeOrgId   当前激活组织 ID
     */
    record MetricsQueryParam(
            String tenantId,
            OffsetDateTime startTime,
            OffsetDateTime endTime,
            String agentCode,
            String bucket,
            boolean dataScopeAll,
            Collection<UUID> allowedOrgIds,
            String userId,
            UUID activeOrgId
    ) {}

    /**
     * 聚合指定时间窗与数据权限范围内的运行核心 KPI（含 TTFT 分位数、总耗时分位数、成功率、工具与 RAG 指标、Token 与费用）。
     *
     * @param param 指标查询参数（含租户与数据权限条件）
     * @return 单行聚合统计 Map
     */
    @Select("""
            <script>
            SELECT
                COUNT(*) AS total_runs,
                COALESCE(SUM(CASE WHEN status = 'SUCCESS' THEN 1 ELSE 0 END), 0) AS success_runs,
                COALESCE(SUM(CASE WHEN status = 'ERROR' OR has_error = TRUE THEN 1 ELSE 0 END), 0) AS error_runs,
                COALESCE(SUM(CASE WHEN has_hitl = TRUE THEN 1 ELSE 0 END), 0) AS hitl_runs,
                COALESCE(PERCENTILE_CONT(0.50) WITHIN GROUP (ORDER BY ttft_ms) FILTER (WHERE ttft_ms IS NOT NULL), 0) AS ttft_p50_ms,
                COALESCE(PERCENTILE_CONT(0.95) WITHIN GROUP (ORDER BY ttft_ms) FILTER (WHERE ttft_ms IS NOT NULL), 0) AS ttft_p95_ms,
                COALESCE(PERCENTILE_CONT(0.99) WITHIN GROUP (ORDER BY ttft_ms) FILTER (WHERE ttft_ms IS NOT NULL), 0) AS ttft_p99_ms,
                COALESCE(AVG(total_duration_ms), 0) AS avg_duration_ms,
                COALESCE(PERCENTILE_CONT(0.95) WITHIN GROUP (ORDER BY total_duration_ms), 0) AS p95_duration_ms,
                COALESCE(SUM(tool_call_count), 0) AS total_tool_calls,
                COALESCE(SUM(tool_error_count), 0) AS total_tool_errors,
                COALESCE(SUM(rag_call_count), 0) AS total_rag_calls,
                COALESCE(SUM(CASE WHEN rag_call_count &gt; 0 AND rag_hit_count &gt; 0 THEN 1 ELSE 0 END), 0) AS rag_hit_runs,
                COALESCE(SUM(CASE WHEN rag_call_count &gt; 0 THEN 1 ELSE 0 END), 0) AS rag_active_runs,
                COALESCE(SUM(prompt_tokens), 0) AS total_prompt_tokens,
                COALESCE(SUM(completion_tokens), 0) AS total_completion_tokens,
                COALESCE(SUM(cached_tokens), 0) AS total_cached_tokens,
                COALESCE(SUM(total_tokens), 0) AS total_tokens,
                COALESCE(SUM(estimated_cost), 0) AS total_cost
            FROM agent_runtime.agent_trace_run
            WHERE tenant_id = #{tenantId}
              AND started_at &gt;= #{startTime}
              AND started_at &lt;= #{endTime}
              <if test="agentCode != null and agentCode != ''">
                AND agent_code = #{agentCode}
              </if>
              <if test="!dataScopeAll">
                <choose>
                  <when test="allowedOrgIds != null and allowedOrgIds.size() > 0">
                    AND (
                      org_id IN
                      <foreach collection="allowedOrgIds" item="oid" open="(" separator="," close=")">#{oid}</foreach>
                      OR (
                        user_id = #{userId}
                        <if test="activeOrgId != null">
                          AND (org_id = #{activeOrgId} OR org_id IS NULL)
                        </if>
                      )
                    )
                  </when>
                  <otherwise>
                    AND user_id = #{userId}
                    <if test="activeOrgId != null">
                      AND (org_id = #{activeOrgId} OR org_id IS NULL)
                    </if>
                  </otherwise>
                </choose>
              </if>
            </script>
            """)
    Map<String, Object> selectMetricsSummary(MetricsQueryParam param);

    /**
     * 按小时或按天聚合指定数据权限范围内的运行趋势序列（运行数、错误数、平均 TTFT、Token 消耗与费用）。
     *
     * @param param 指标查询参数（含租户、时间粒度与数据权限条件）
     * @return 时间序列聚合结果列表
     */
    @Select("""
            <script>
            SELECT
                TO_CHAR(t.bucket_ts,
                    CASE WHEN #{bucket} = 'hour' THEN 'MM-DD HH24:00' ELSE 'YYYY-MM-DD' END) AS bucket_label,
                COUNT(*) AS total_runs,
                COALESCE(SUM(CASE WHEN t.status = 'SUCCESS' THEN 1 ELSE 0 END), 0) AS success_runs,
                COALESCE(SUM(CASE WHEN t.status = 'ERROR' OR t.has_error = TRUE THEN 1 ELSE 0 END), 0) AS error_runs,
                COALESCE(AVG(t.ttft_ms) FILTER (WHERE t.ttft_ms IS NOT NULL), 0) AS avg_ttft_ms,
                COALESCE(AVG(t.total_duration_ms), 0) AS avg_duration_ms,
                COALESCE(SUM(t.total_tokens), 0) AS total_tokens,
                COALESCE(SUM(t.estimated_cost), 0) AS total_cost
            FROM (
                SELECT
                    DATE_TRUNC(#{bucket}, started_at) AS bucket_ts,
                    status,
                    has_error,
                    ttft_ms,
                    total_duration_ms,
                    total_tokens,
                    estimated_cost
                FROM agent_runtime.agent_trace_run
                WHERE tenant_id = #{tenantId}
                  AND started_at &gt;= #{startTime}
                  AND started_at &lt;= #{endTime}
                  <if test="agentCode != null and agentCode != ''">
                    AND agent_code = #{agentCode}
                  </if>
                  <if test="!dataScopeAll">
                    <choose>
                      <when test="allowedOrgIds != null and allowedOrgIds.size() > 0">
                        AND (
                          org_id IN
                          <foreach collection="allowedOrgIds" item="oid" open="(" separator="," close=")">#{oid}</foreach>
                          OR (
                            user_id = #{userId}
                            <if test="activeOrgId != null">
                              AND (org_id = #{activeOrgId} OR org_id IS NULL)
                            </if>
                          )
                        )
                      </when>
                      <otherwise>
                        AND user_id = #{userId}
                        <if test="activeOrgId != null">
                          AND (org_id = #{activeOrgId} OR org_id IS NULL)
                        </if>
                      </otherwise>
                    </choose>
                  </if>
            ) t
            GROUP BY t.bucket_ts
            ORDER BY t.bucket_ts ASC
            </script>
            """)
    List<Map<String, Object>> selectMetricsTrend(MetricsQueryParam param);
}
