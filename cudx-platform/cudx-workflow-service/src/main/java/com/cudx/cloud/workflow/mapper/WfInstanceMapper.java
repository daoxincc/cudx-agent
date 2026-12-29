package com.cudx.cloud.workflow.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.UUID;

/**
 * 流程实例表 Mapper。
 */
@Mapper
public interface WfInstanceMapper extends BaseMapper<WfInstanceEntity> {

    /**
     * 获取指定流程实例的事务级排他咨询锁（事务提交或回滚时自动释放）。
     * <p>
     * 用于串行化同一流程实例下的审批、转办、加签、退回、终止与失败重试等状态迁移操作，
     * 防止多人会签或并行分支并发推进时相互覆盖 {@code current_node_ids} / {@code variables}。
     *
     * @param instanceId 流程实例主键 ID
     * @return 占位返回值
     */
    @Select("SELECT pg_advisory_xact_lock(hashtext('wf_inst:' || CAST(#{instanceId} AS text)))")
    String lockInstanceExclusive(@Param("instanceId") UUID instanceId);
}
