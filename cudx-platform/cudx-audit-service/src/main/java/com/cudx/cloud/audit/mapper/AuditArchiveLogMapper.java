package com.cudx.cloud.audit.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.audit.entity.AuditArchiveLogEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 审计冷热分离归档记录 MyBatis-Plus Mapper 接口。
 */
@Mapper
public interface AuditArchiveLogMapper extends BaseMapper<AuditArchiveLogEntity> {

    /**
     * 串行执行同一租户的手动与定时归档，事务结束自动释放。
     * @param tenantId 租户编号
     * @return 数据库锁函数的占位返回值
     */
    @Select("SELECT pg_advisory_xact_lock(hashtextextended('audit_archive:' || #{tenantId}, 0))")
    String lockTenant(@Param("tenantId") String tenantId);
}
