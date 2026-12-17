package com.cudx.cloud.integration.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.integration.entity.IntEndpointEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 外部接口定义 Mapper。
 */
@Mapper
public interface IntEndpointMapper extends BaseMapper<IntEndpointEntity> {
}
