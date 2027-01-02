package com.cudx.cloud.retrieval.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.retrieval.entity.KnowledgeBaseEntity;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 知识库 MyBatis-Plus Mapper 接口。
 */
public interface KnowledgeBaseMapper extends BaseMapper<KnowledgeBaseEntity> {

    /**
     * 摄取开始时读取的向量配置。
     *
     * @param modelId 向量模型标识，空值表示租户默认模型
     * @param dimension 原向量维度，空值表示尚未探测
     */
    record EmbeddingSnapshot(UUID modelId, Integer dimension) {
    }

    /**
     * 只有模型和原维度均未变化时才回填，避免迟到任务覆盖后续配置。
     *
     * @param tenantId 租户标识
     * @param kbId 知识库标识
     * @param snapshot 摄取前配置
     * @param dimension 本次实际写入的向量维度
     * @return 更新行数，配置变化或知识库已删除时为零
     */
    @Update("""
            UPDATE retrieval.knowledge_base
            SET embedding_dim = #{dimension}, updated_at = CURRENT_TIMESTAMP
            WHERE tenant_id = #{tenantId} AND id = #{kbId}
              AND embedding_model_id IS NOT DISTINCT FROM #{snapshot.modelId}
              AND embedding_dim IS NOT DISTINCT FROM #{snapshot.dimension}
            """)
    int backfillEmbeddingDimension(@Param("tenantId") String tenantId, @Param("kbId") UUID kbId,
                                   @Param("snapshot") EmbeddingSnapshot snapshot, @Param("dimension") int dimension);

    /**
     * 按租户查询知识库列表并附带文档数、切片总数及结构化摄取/检索配置。
     *
     * @param tenantId 租户标识
     * @return 知识库统计列表
     */
    @Select("""
            SELECT kb.id, kb.org_id, kb.user_id, kb.name, kb.description,
                   kb.embedding_model_id, kb.rerank_model_id, kb.embedding_dim, kb.visibility_scope,
                   kb.chunk_strategy, kb.chunk_delimiter,
                   kb.chunk_size, kb.chunk_overlap,
                   kb.ingestion_config::text AS ingestion_config,
                   kb.retrieval_config::text AS retrieval_config,
                   kb.created_at, kb.updated_at,
                   (SELECT COUNT(*) FROM retrieval.document_file d WHERE d.kb_id = kb.id AND d.tenant_id = kb.tenant_id) AS doc_count,
                   (SELECT COALESCE(SUM(d.chunk_count), 0) FROM retrieval.document_file d WHERE d.kb_id = kb.id AND d.tenant_id = kb.tenant_id) AS total_chunks
            FROM retrieval.knowledge_base kb
            WHERE kb.tenant_id = #{tenantId}
            ORDER BY kb.created_at DESC
            """)
    List<Map<String, Object>> selectKnowledgeBasesWithStats(@Param("tenantId") String tenantId);
}
