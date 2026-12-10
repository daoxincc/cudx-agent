package com.cudx.cloud.audit.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.audit.entity.AuditDataChangeEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 数据变更审计 MyBatis-Plus Mapper 接口。
 */
@Mapper
public interface AuditDataChangeMapper extends BaseMapper<AuditDataChangeEntity> {
}
