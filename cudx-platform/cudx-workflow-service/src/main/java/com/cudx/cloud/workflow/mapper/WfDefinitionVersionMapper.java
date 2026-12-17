package com.cudx.cloud.workflow.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.workflow.entity.WfDefinitionVersionEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 流程定义版本快照表 Mapper。
 */
@Mapper
public interface WfDefinitionVersionMapper extends BaseMapper<WfDefinitionVersionEntity> {
}
