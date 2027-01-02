package com.cudx.cloud.retrieval.mapper;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 文档切片与多语言混合检索 MyBatis Mapper 接口。
 */
public interface DocumentChunkMapper {

    /**
     * 切片写入参数对象（支持标准切片、父切片、子切片解耦存储及多语言分词全文索引）。
     *
     * @param id               切片主键 ID
     * @param tenantId         租户标识
     * @param orgId            归属组织 ID（可为空）
     * @param kbId             所属知识库 ID（可为空）
     * @param docId            所属文档 ID
     * @param sessionId        所属会话 ID（可为空）
     * @param parentChunkId    所属父切片 ID（仅 CHILD 切片有值）
     * @param chunkType        切片存储类型（STANDARD / PARENT / CHILD）
     * @param chunkIndex       切片序号
     * @param content          切片展示原文
     * @param indexContent     上下文增强后的建索文本（可为空）
     * @param tokenizedContent 经多语言分词器处理后的空格分隔词元串（用于构建 tsvector）
     * @param metadata         JSONB 元数据字符串
     * @param embedding        向量字面量（PARENT 切片或向量失败时为空）
     * @param embeddingModelId 入库或查询时绑定的向量模型，默认模型为空
     * @param embeddingDim     向量维度（可为空）
     * @param tokenCount       近似 Token 数量
     */
    record ChunkInsertParam(
            UUID id,
            String tenantId,
            UUID orgId,
            UUID kbId,
            UUID docId,
            UUID sessionId,
            UUID parentChunkId,
            String chunkType,
            int chunkIndex,
            String content,
            String indexContent,
            String tokenizedContent,
            String metadata,
            String embedding,
            Integer embeddingDim,
            UUID embeddingModelId,
            int tokenCount
    ) {}

    /**
     * 向量检索参数对象（强制绑定租户与已授权范围，支持指定维度以命中局部 HNSW 索引）。
     *
     * @param tenantId       租户标识
     * @param userId         当前用户 ID（用于隔离会话临时附件）
     * @param queryVec       查询向量字面量
     * @param embeddingModelId 入库或查询时绑定的向量模型，默认模型为空
     * @param embeddingDim   限定检索的向量维度（命中 768/1024/1536 局部 HNSW 索引，其余维度通用匹配）
     * @param kbIds          已授权知识库 ID 过滤列表
     * @param docIds         已授权文档 ID 过滤列表
     * @param sessionId      会话 ID 过滤条件
     * @param candidateLimit 候选集上限
     */
    record VectorSearchParam(
            String tenantId,
            String userId,
            String queryVec,
            Integer embeddingDim,
            UUID embeddingModelId,
            List<UUID> kbIds,
            List<UUID> docIds,
            UUID sessionId,
            int candidateLimit
    ) {}

    /**
     * 多语言关键词全文检索参数对象（强制绑定租户与已授权范围）。
     *
     * @param tenantId       租户标识
     * @param userId         当前用户 ID
     * @param rawQuery       用户原始问句（用于 trigram 相似度评分）
     * @param tsQueryExpr    多语言分词构造的安全 tsquery 表达式（如 {@code 差旅 | 报销 | 标准}）
     * @param likePattern    ILIKE 模糊匹配模式
     * @param kbIds          已授权知识库 ID 过滤列表
     * @param docIds         已授权文档 ID 过滤列表
     * @param sessionId      会话 ID 过滤条件
     * @param candidateLimit 候选集上限
     */
    record KeywordSearchParam(
            String tenantId,
            String userId,
            String rawQuery,
            String tsQueryExpr,
            String likePattern,
            List<UUID> kbIds,
            List<UUID> docIds,
            UUID sessionId,
            int candidateLimit
    ) {}

    /**
     * 相邻切片查询参数对象（用于邻接窗口上下文扩展）。
     *
     * @param tenantId 租户标识
     * @param docId    文档 ID
     * @param minIndex 起始切片序号（含）
     * @param maxIndex 结束切片序号（含）
     */
    record AdjacentChunkQuery(
            String tenantId,
            UUID docId,
            int minIndex,
            int maxIndex
    ) {}

    /**
     * 查询指定文档的可检索切片列表（自动左连接父块表还原父块原文，排除纯承载用的 PARENT 行，最多 500 条）。
     *
     * @param tenantId 租户标识
     * @param docId 文档 ID
     * @return 切片列表
     */
    @Select("""
            SELECT c.id, c.chunk_index, c.content, c.index_content,
                   char_length(c.content) AS char_count,
                   c.token_count,
                   (c.embedding IS NOT NULL) AS has_embedding,
                   c.embedding_dim,
                   COALESCE(c.chunk_type, 'STANDARD') AS chunk_type,
                   COALESCE(c.metadata->>'chunkMode', 'STANDARD') AS chunk_mode,
                   c.metadata->>'headingPath' AS heading_path,
                   (c.metadata->>'pageNo')::int AS page_no,
                   c.parent_chunk_id,
                   (c.metadata->>'parentIndex')::int AS parent_index,
                   COALESCE(p.content, c.metadata->>'parentContent') AS parent_content,
                   c.created_at
            FROM retrieval.document_chunk c
            LEFT JOIN retrieval.document_chunk p ON c.parent_chunk_id = p.id AND p.tenant_id = c.tenant_id AND p.doc_id = c.doc_id
            WHERE c.tenant_id = #{tenantId} AND c.doc_id = #{docId}
              AND COALESCE(c.chunk_type, 'STANDARD') <> 'PARENT'
            ORDER BY c.chunk_index ASC
            LIMIT 500
            """)
    List<Map<String, Object>> selectChunksByDocId(@Param("tenantId") String tenantId, @Param("docId") UUID docId);

    /**
     * 按知识库 ID 删除全部关联切片。
     *
     * @param tenantId 租户标识
     * @param kbId 知识库 ID
     */
    @Delete("DELETE FROM retrieval.document_chunk WHERE tenant_id = #{tenantId} AND kb_id = #{kbId}")
    void deleteByKbId(@Param("tenantId") String tenantId, @Param("kbId") UUID kbId);

    /**
     * 按文档 ID 删除全部关联切片。
     *
     * @param tenantId 租户标识
     * @param docId 文档 ID
     */
    @Delete("DELETE FROM retrieval.document_chunk WHERE tenant_id = #{tenantId} AND doc_id = #{docId}")
    void deleteByDocId(@Param("tenantId") String tenantId, @Param("docId") UUID docId);

    /**
     * 写入文档切片（统一支持标准切片、父切片、子切片与多语言分词全文索引）。
     *
     * @param param 切片写入参数
     */
    @Insert("""
            INSERT INTO retrieval.document_chunk
                (id, tenant_id, org_id, kb_id, doc_id, session_id, parent_chunk_id, chunk_type,
                 chunk_index, content, index_content, metadata, embedding, embedding_dim, embedding_model_id, token_count, content_tsv)
            VALUES (#{id}, #{tenantId}, #{orgId}, #{kbId}, #{docId}, #{sessionId}, #{parentChunkId}, #{chunkType},
                    #{chunkIndex}, #{content}, #{indexContent}, CAST(COALESCE(#{metadata}, '{}') AS jsonb),
                    CAST(#{embedding} AS vector), #{embeddingDim}, #{embeddingModelId}, #{tokenCount},
                    to_tsvector('simple', COALESCE(#{tokenizedContent}, '')))
            """)
    void insertChunk(ChunkInsertParam param);

    /**
     * 执行语义向量召回（SQL 层强制租户与已授权范围隔离；当维度匹配已建 HNSW 索引时自动走局部表达式索引加速）。
     *
     * @param param 向量检索参数
     * @return 候选切片列表
     */
    @Select("""
            <script>
            SELECT c.id::text AS chunk_id, d.id::text AS doc_id, d.file_name, c.chunk_index, c.content,
                   COALESCE(c.chunk_type, 'STANDARD') AS chunk_type,
                   COALESCE(c.metadata->>'chunkMode', 'STANDARD') AS chunk_mode,
                   c.metadata->>'headingPath' AS heading_path,
                   (c.metadata->>'pageNo')::int AS page_no,
                   c.parent_chunk_id::text AS parent_chunk_id,
                   (c.metadata->>'parentIndex')::int AS parent_index,
                   COALESCE(p.content, c.metadata->>'parentContent') AS parent_content,
                   <choose>
                       <when test="embeddingDim == 768">
                           (1 - ((c.embedding::vector(768)) &lt;=&gt; CAST(#{queryVec} AS vector(768)))) AS vec_score
                       </when>
                       <when test="embeddingDim == 1024">
                           (1 - ((c.embedding::vector(1024)) &lt;=&gt; CAST(#{queryVec} AS vector(1024)))) AS vec_score
                       </when>
                       <when test="embeddingDim == 1536">
                           (1 - ((c.embedding::vector(1536)) &lt;=&gt; CAST(#{queryVec} AS vector(1536)))) AS vec_score
                       </when>
                       <otherwise>
                           (1 - (c.embedding &lt;=&gt; CAST(#{queryVec} AS vector))) AS vec_score
                       </otherwise>
                   </choose>
            FROM retrieval.document_chunk c
            JOIN retrieval.document_file d ON c.doc_id = d.id
            LEFT JOIN retrieval.document_chunk p ON c.parent_chunk_id = p.id AND p.tenant_id = c.tenant_id AND p.doc_id = c.doc_id
            WHERE c.tenant_id = #{tenantId}
              AND d.tenant_id = #{tenantId}
              AND COALESCE(c.chunk_type, 'STANDARD') &lt;&gt; 'PARENT'
              AND (
                <trim prefixOverrides="OR ">
                    <if test="kbIds != null and kbIds.size() > 0">
                        OR c.kb_id IN
                        <foreach collection="kbIds" item="id" open="(" separator="," close=")">#{id}</foreach>
                    </if>
                    <if test="docIds != null and docIds.size() > 0">
                        OR c.doc_id IN
                        <foreach collection="docIds" item="id" open="(" separator="," close=")">#{id}</foreach>
                    </if>
                    <if test="sessionId != null">
                        OR (c.session_id = #{sessionId} AND d.user_id = #{userId})
                    </if>
                    <if test="(kbIds == null or kbIds.size() == 0) and (docIds == null or docIds.size() == 0) and sessionId == null">
                        1 = 0
                    </if>
                </trim>
              )
              AND c.embedding IS NOT NULL
              AND c.embedding_dim = #{embeddingDim}
              AND c.embedding_model_id IS NOT DISTINCT FROM CAST(#{embeddingModelId} AS uuid)
            <choose>
                <when test="embeddingDim == 768">
                    ORDER BY (c.embedding::vector(768)) &lt;=&gt; CAST(#{queryVec} AS vector(768)) ASC
                </when>
                <when test="embeddingDim == 1024">
                    ORDER BY (c.embedding::vector(1024)) &lt;=&gt; CAST(#{queryVec} AS vector(1024)) ASC
                </when>
                <when test="embeddingDim == 1536">
                    ORDER BY (c.embedding::vector(1536)) &lt;=&gt; CAST(#{queryVec} AS vector(1536)) ASC
                </when>
                <otherwise>
                    ORDER BY c.embedding &lt;=&gt; CAST(#{queryVec} AS vector) ASC
                </otherwise>
            </choose>
            LIMIT #{candidateLimit}
            </script>
            """)
    List<Map<String, Object>> searchByVector(VectorSearchParam param);

    /**
     * 执行多语言分词全文召回（两阶段粗精排：先走 GIN 倒排索引与轻量 {@code ts_rank} 粗筛 Top 候选，
     * 再仅对粗筛结果执行 {@code ts_rank_cd} 与三元组 {@code word_similarity} 精排，强制租户与权限隔离）。
     *
     * @param param 关键词检索参数
     * @return 候选切片列表
     */
    @Select("""
            <script>
            <choose>
                <when test="tsQueryExpr != null and tsQueryExpr != ''">
                    WITH rough AS MATERIALIZED (
                        SELECT c.id, c.tenant_id, c.doc_id, d.file_name, c.chunk_index, c.content, c.index_content,
                               c.chunk_type, c.metadata, c.parent_chunk_id, c.content_tsv,
                               ts_rank(c.content_tsv, to_tsquery('simple', #{tsQueryExpr}), 32) AS rough_rank
                        FROM retrieval.document_chunk c
                        JOIN retrieval.document_file d ON c.doc_id = d.id
                        WHERE c.tenant_id = #{tenantId}
                          AND d.tenant_id = #{tenantId}
                          AND COALESCE(c.chunk_type, 'STANDARD') &lt;&gt; 'PARENT'
                          AND (
                            <trim prefixOverrides="OR ">
                                <if test="kbIds != null and kbIds.size() > 0">
                                    OR c.kb_id IN
                                    <foreach collection="kbIds" item="id" open="(" separator="," close=")">#{id}</foreach>
                                </if>
                                <if test="docIds != null and docIds.size() > 0">
                                    OR c.doc_id IN
                                    <foreach collection="docIds" item="id" open="(" separator="," close=")">#{id}</foreach>
                                </if>
                                <if test="sessionId != null">
                                    OR (c.session_id = #{sessionId} AND d.user_id = #{userId})
                                </if>
                                <if test="(kbIds == null or kbIds.size() == 0) and (docIds == null or docIds.size() == 0) and sessionId == null">
                                    1 = 0
                                </if>
                            </trim>
                          )
                          AND c.content_tsv @@ to_tsquery('simple', #{tsQueryExpr})
                        ORDER BY rough_rank DESC
                        LIMIT GREATEST(#{candidateLimit} * 3, 120)
                    )
                    SELECT c.id::text AS chunk_id, c.doc_id::text AS doc_id, c.file_name, c.chunk_index, c.content,
                           COALESCE(c.chunk_type, 'STANDARD') AS chunk_type,
                           COALESCE(c.metadata->>'chunkMode', 'STANDARD') AS chunk_mode,
                           c.metadata->>'headingPath' AS heading_path,
                           (c.metadata->>'pageNo')::int AS page_no,
                           c.parent_chunk_id::text AS parent_chunk_id,
                           (c.metadata->>'parentIndex')::int AS parent_index,
                           COALESCE(p.content, c.metadata->>'parentContent') AS parent_content,
                           (
                             ts_rank_cd(c.content_tsv, to_tsquery('simple', #{tsQueryExpr}), 32)
                             + word_similarity(#{rawQuery}, COALESCE(c.index_content, c.content))
                           ) AS kw_score
                    FROM rough c
                    LEFT JOIN retrieval.document_chunk p ON c.parent_chunk_id = p.id AND p.tenant_id = c.tenant_id AND p.doc_id = c.doc_id
                    ORDER BY kw_score DESC
                    LIMIT #{candidateLimit}
                </when>
                <otherwise>
                    SELECT c.id::text AS chunk_id, d.id::text AS doc_id, d.file_name, c.chunk_index, c.content,
                           COALESCE(c.chunk_type, 'STANDARD') AS chunk_type,
                           COALESCE(c.metadata->>'chunkMode', 'STANDARD') AS chunk_mode,
                           c.metadata->>'headingPath' AS heading_path,
                           (c.metadata->>'pageNo')::int AS page_no,
                           c.parent_chunk_id::text AS parent_chunk_id,
                           (c.metadata->>'parentIndex')::int AS parent_index,
                           COALESCE(p.content, c.metadata->>'parentContent') AS parent_content,
                           word_similarity(#{rawQuery}, COALESCE(c.index_content, c.content)) AS kw_score
                    FROM retrieval.document_chunk c
                    JOIN retrieval.document_file d ON c.doc_id = d.id
                    LEFT JOIN retrieval.document_chunk p ON c.parent_chunk_id = p.id AND p.tenant_id = c.tenant_id AND p.doc_id = c.doc_id
                    WHERE c.tenant_id = #{tenantId}
                      AND d.tenant_id = #{tenantId}
                      AND COALESCE(c.chunk_type, 'STANDARD') &lt;&gt; 'PARENT'
                      AND (
                        <trim prefixOverrides="OR ">
                            <if test="kbIds != null and kbIds.size() > 0">
                                OR c.kb_id IN
                                <foreach collection="kbIds" item="id" open="(" separator="," close=")">#{id}</foreach>
                            </if>
                            <if test="docIds != null and docIds.size() > 0">
                                OR c.doc_id IN
                                <foreach collection="docIds" item="id" open="(" separator="," close=")">#{id}</foreach>
                            </if>
                            <if test="sessionId != null">
                                OR (c.session_id = #{sessionId} AND d.user_id = #{userId})
                            </if>
                            <if test="(kbIds == null or kbIds.size() == 0) and (docIds == null or docIds.size() == 0) and sessionId == null">
                                1 = 0
                            </if>
                        </trim>
                      )
                      AND c.content ILIKE #{likePattern}
                    ORDER BY kw_score DESC
                    LIMIT #{candidateLimit}
                </otherwise>
            </choose>
            </script>
            """)
    List<Map<String, Object>> searchByKeyword(KeywordSearchParam param);

    /**
     * 查询同一文档指定序号区间内的标准切片，供邻接窗口上下文扩展后处理器使用。
     *
     * @param query 邻接查询参数
     * @return 按序号升序排列的相邻切片列表
     */
    @Select("""
            SELECT chunk_index, content
            FROM retrieval.document_chunk
            WHERE tenant_id = #{tenantId}
              AND doc_id = #{docId}
              AND COALESCE(chunk_type, 'STANDARD') = 'STANDARD'
              AND chunk_index BETWEEN #{minIndex} AND #{maxIndex}
            ORDER BY chunk_index ASC
            """)
    List<Map<String, Object>> selectAdjacentChunks(AdjacentChunkQuery query);
}
