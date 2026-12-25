package com.cudx.cloud.retrieval.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.retrieval.entity.RagEvalQueryEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * RAG 评测集 Query 标注条目数据访问 Mapper。
 */
@Mapper
public interface RagEvalQueryMapper extends BaseMapper<RagEvalQueryEntity> {
}
