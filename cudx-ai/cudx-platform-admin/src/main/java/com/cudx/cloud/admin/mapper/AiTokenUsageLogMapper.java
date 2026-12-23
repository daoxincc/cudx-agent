package com.cudx.cloud.admin.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.admin.entity.AiTokenUsageLogEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * AI Token 逐笔消耗明细流水表数据访问接口。
 */
@Mapper
public interface AiTokenUsageLogMapper extends BaseMapper<AiTokenUsageLogEntity> {
}
