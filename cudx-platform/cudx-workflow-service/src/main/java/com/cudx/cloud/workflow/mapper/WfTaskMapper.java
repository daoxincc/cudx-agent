package com.cudx.cloud.workflow.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.workflow.entity.WfTaskEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 人工审批任务表 Mapper。
 */
@Mapper
public interface WfTaskMapper extends BaseMapper<WfTaskEntity> {
}
