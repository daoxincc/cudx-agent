package com.cudx.cloud.retrieval.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.retrieval.entity.RagEvalDatasetEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * RAG 评测集数据访问 Mapper。
 */
@Mapper
public interface RagEvalDatasetMapper extends BaseMapper<RagEvalDatasetEntity> {
}
