package com.cudx.cloud.workflow.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.UUID;

/**
 * 流程实例表 Mapper。
 */
@Mapper
public interface WfInstanceMapper extends BaseMapper<WfInstanceEntity> {

    /**
     * 幂等插入带 {@code request_id} 的流程实例（冲突时 {@code DO NOTHING}，避免触发 PostgreSQL 事务中止 25P02）。
     *
     * @param entity 待插入流程实例实体
     * @return 实际插入行数（1 表示首次插入成功，0 表示同一 {@code (tenant_id, request_id)} 已存在）
     */
    @Insert("""
            INSERT INTO workflow_center.wf_instance (
                id, tenant_id, org_id, definition_id, version, flow_code, flow_name, title,
                biz_key, request_id, request_digest, starter_id, starter_name, status,
                current_node_ids, form_data, variables, frozen_dependencies, error_message,
                started_at, finished_at, updated_at
            ) VALUES (
                #{id}, #{tenantId}, #{orgId}, #{definitionId}, #{version}, #{flowCode}, #{flowName}, #{title},
                #{bizKey}, #{requestId}, #{requestDigest}, #{starterId}, #{starterName}, #{status},
                CAST(#{currentNodeIds} AS jsonb), CAST(#{formData} AS jsonb),
                CAST(#{variables} AS jsonb), CAST(#{frozenDependencies} AS jsonb), #{errorMessage},
                #{startedAt}, #{finishedAt}, #{updatedAt}
            )
            ON CONFLICT (tenant_id, request_id)
            WHERE request_id IS NOT NULL AND request_id <> ''
            DO NOTHING
            """)
    int insertIgnoreRequestIdConflict(WfInstanceEntity entity);

    /**
     * 获取指定流程实例的事务级排他咨询锁（事务提交或回滚时自动释放）。
     * <p>
     * 用于串行化同一流程实例下的审批、转办、加签、退回、终止与失败重试等状态迁移操作，
     * 防止多人会签或并行分支并发推进时相互覆盖 {@code current_node_ids} / {@code variables}。
     *
     * @param instanceId 流程实例主键 ID
     * @return 占位返回值
     */
    // 加锁必须访问数据库，锁后重读不能命中当前事务加锁前的查询缓存。
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT pg_advisory_xact_lock(hashtext('wf_inst:' || CAST(#{instanceId} AS text)))")
    String lockInstanceExclusive(@Param("instanceId") UUID instanceId);
}
