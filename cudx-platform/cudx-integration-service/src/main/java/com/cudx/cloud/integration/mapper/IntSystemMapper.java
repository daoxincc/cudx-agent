package com.cudx.cloud.integration.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.integration.entity.IntSystemEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 外部系统连接器 Mapper。
 */
@Mapper
public interface IntSystemMapper extends BaseMapper<IntSystemEntity> {
}
