package com.cudx.cloud.retrieval.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.retrieval.entity.RagEvalResultEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 单条 Query 评测明细与归因快照数据访问 Mapper。
 */
@Mapper
public interface RagEvalResultMapper extends BaseMapper<RagEvalResultEntity> {
}
