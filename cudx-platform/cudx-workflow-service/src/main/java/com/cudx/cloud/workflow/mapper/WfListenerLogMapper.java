package com.cudx.cloud.workflow.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.workflow.entity.WfListenerLogEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 工作流业务监听器执行日志 Mapper。
 */
@Mapper
public interface WfListenerLogMapper extends BaseMapper<WfListenerLogEntity> {
}
