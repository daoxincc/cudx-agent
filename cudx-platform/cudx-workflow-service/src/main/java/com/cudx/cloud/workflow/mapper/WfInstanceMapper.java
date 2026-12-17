package com.cudx.cloud.workflow.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 流程实例表 Mapper。
 */
@Mapper
public interface WfInstanceMapper extends BaseMapper<WfInstanceEntity> {
}
