package com.cudx.cloud.audit.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.audit.entity.AuditLoginLogEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 登录审计日志 Mapper。
 */
@Mapper
public interface AuditLoginLogMapper extends BaseMapper<AuditLoginLogEntity> {
}
