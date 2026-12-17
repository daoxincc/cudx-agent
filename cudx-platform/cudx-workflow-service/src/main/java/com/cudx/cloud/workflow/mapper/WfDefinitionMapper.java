package com.cudx.cloud.workflow.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.workflow.entity.WfDefinitionEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 流程定义主表 Mapper。
 */
@Mapper
public interface WfDefinitionMapper extends BaseMapper<WfDefinitionEntity> {
}
