package com.cudx.cloud.integration.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.integration.entity.IntInvokeLogEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 外部接口调用日志 Mapper。
 */
@Mapper
public interface IntInvokeLogMapper extends BaseMapper<IntInvokeLogEntity> {
}
