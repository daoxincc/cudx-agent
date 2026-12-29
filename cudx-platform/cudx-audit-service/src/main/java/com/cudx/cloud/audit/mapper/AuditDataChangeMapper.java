package com.cudx.cloud.audit.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.audit.entity.AuditDataChangeEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 数据变更审计 MyBatis-Plus Mapper 接口。
 */
@Mapper
public interface AuditDataChangeMapper extends BaseMapper<AuditDataChangeEntity> {

    /**
     * 获取数据变更审计哈希链的事务级咨询锁（事务提交或回滚时自动释放）。
     *
     * @param lockKey 全局锁键值
     * @return 空结果
     */
    @Select("SELECT pg_advisory_xact_lock(#{lockKey})")
    String acquireChainLock(@Param("lockKey") long lockKey);
}
