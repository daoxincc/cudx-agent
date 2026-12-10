package com.cudx.cloud.audit.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.audit.entity.AuditAlertEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 审计实时异常告警 MyBatis-Plus Mapper 接口。
 */
@Mapper
public interface AuditAlertMapper extends BaseMapper<AuditAlertEntity> {
}
