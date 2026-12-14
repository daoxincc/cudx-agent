package com.cudx.cloud.system.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.system.entity.SysUserAssignmentEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 用户-组织-角色任职关联 Mapper。
 */
@Mapper
public interface SysUserAssignmentMapper extends BaseMapper<SysUserAssignmentEntity> {
}
