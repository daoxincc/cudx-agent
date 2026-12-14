package com.cudx.cloud.audit.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.audit.entity.AuditArchiveLogEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 审计冷热分离归档记录 MyBatis-Plus Mapper 接口。
 */
@Mapper
public interface AuditArchiveLogMapper extends BaseMapper<AuditArchiveLogEntity> {
}
