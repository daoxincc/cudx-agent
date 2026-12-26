package com.cudx.cloud.runtime.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.runtime.entity.AgentTraceSpanEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * Agent 全链路层级化 Span 表 Mapper。
 */
@Mapper
public interface AgentTraceSpanMapper extends BaseMapper<AgentTraceSpanEntity> {
}
