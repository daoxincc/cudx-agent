package com.cudx.cloud.retrieval.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.retrieval.entity.RagEvalRunEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.UUID;

/**
 * RAG 评测实验运行批次数据访问 Mapper。
 */
@Mapper
public interface RagEvalRunMapper extends BaseMapper<RagEvalRunEntity> {

    /**
     * 获取评测集级共享事务锁（允许多个实验并发创建，与评测集删除的排他锁互斥）。
     *
     * @param datasetId 评测集主键 ID
     * @return 占位返回值
     */
    @Select("SELECT pg_advisory_xact_lock_shared(hashtext('rag_dataset:' || CAST(#{datasetId} AS text)))")
    String lockDatasetShared(@Param("datasetId") UUID datasetId);

    /**
     * 获取评测集级排他事务锁（删除评测集时阻止并发创建新实验）。
     *
     * @param datasetId 评测集主键 ID
     * @return 占位返回值
     */
    @Select("SELECT pg_advisory_xact_lock(hashtext('rag_dataset:' || CAST(#{datasetId} AS text)))")
    String lockDatasetExclusive(@Param("datasetId") UUID datasetId);

    /**
     * 获取单次实验级排他事务锁（串行化实验删除与评测结果落库，消除孤立结果窗口）。
     *
     * @param runId 实验主键 ID
     * @return 占位返回值
     */
    @Select("SELECT pg_advisory_xact_lock(hashtext('rag_eval_run:' || CAST(#{runId} AS text)))")
    String lockRunExclusive(@Param("runId") UUID runId);
}
