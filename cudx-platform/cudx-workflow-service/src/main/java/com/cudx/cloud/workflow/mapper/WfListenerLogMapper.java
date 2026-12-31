package com.cudx.cloud.workflow.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.workflow.entity.WfListenerLogEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 工作流业务监听器执行日志 Mapper。
 */
@Mapper
public interface WfListenerLogMapper extends BaseMapper<WfListenerLogEntity> {

    /**
     * 获取指定监听事件 {@code (tenantId, eventId)} 的事务级排他咨询锁（事务提交或回滚时自动释放）。
     * <p>
     * 用于串行化同一监听事件的自动续跑与手工重试（以及并发手工重试），消除 Check-Then-Act 并发双调窗口；
     * 锁粒度限定在单个事件，不抢占 {@code wf_instance} 锁，严格位于全局锁序最底层，无死锁风险。
     *
     * @param tenantId 租户 ID
     * @param eventId  监听事件幂等 ID
     * @return 占位返回值
     */
    // 加锁必须访问数据库，锁后重读不能命中当前事务加锁前的查询缓存。
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT pg_advisory_xact_lock(hashtext('wf_listener_event:' || #{tenantId} || ':' || #{eventId}))")
    String lockEventExclusive(@Param("tenantId") String tenantId, @Param("eventId") String eventId);
}
