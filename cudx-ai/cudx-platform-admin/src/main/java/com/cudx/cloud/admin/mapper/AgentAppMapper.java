package com.cudx.cloud.admin.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.admin.entity.AgentAppEntity;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * Agent 应用主表 MyBatis-Plus Mapper 接口。
 */
public interface AgentAppMapper extends BaseMapper<AgentAppEntity> {

    /**
     * 获取指定应用发布流程的事务级咨询锁，串行化同一应用的并发版本号分配。
     *
     * @param lockKey 应用级锁键
     * @return 空结果
     */
    @Select("SELECT pg_advisory_xact_lock(hashtextextended(#{lockKey}, 0))")
    String acquirePublishLock(@Param("lockKey") String lockKey);
}
