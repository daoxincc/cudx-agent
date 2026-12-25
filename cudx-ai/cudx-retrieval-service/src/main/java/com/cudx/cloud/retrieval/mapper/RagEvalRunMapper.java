package com.cudx.cloud.retrieval.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.retrieval.entity.RagEvalRunEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * RAG 评测实验运行批次数据访问 Mapper。
 */
@Mapper
public interface RagEvalRunMapper extends BaseMapper<RagEvalRunEntity> {
}
