package com.cudx.cloud.workflow.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.workflow.entity.WfNodeExecutionEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 节点执行轨迹表 Mapper。
 */
@Mapper
public interface WfNodeExecutionMapper extends BaseMapper<WfNodeExecutionEntity> {
}
