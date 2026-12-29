package com.cudx.cloud.admin.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.admin.entity.AgentTraceReceiptEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * Trace 与外部动作回执事后补记关联 Mapper（Wave 1 G3）。
 */
@Mapper
public interface AgentTraceReceiptMapper extends BaseMapper<AgentTraceReceiptEntity> {
}
