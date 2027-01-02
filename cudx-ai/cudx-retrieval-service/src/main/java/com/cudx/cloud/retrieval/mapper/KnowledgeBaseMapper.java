package com.cudx.cloud.retrieval.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.retrieval.entity.KnowledgeBaseEntity;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * 知识库 MyBatis-Plus Mapper 接口。
 */
public interface KnowledgeBaseMapper extends BaseMapper<KnowledgeBaseEntity> {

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
