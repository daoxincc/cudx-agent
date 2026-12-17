package com.cudx.cloud.retrieval.mapper;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 文档切片与 pgvector / 全文混合检索 MyBatis Mapper 接口。
 */
public interface DocumentChunkMapper {

    /**
     * 切片写入参数对象。
     *
     * @param id          切片主键 ID
     * @param tenantId    租户标识
     * @param orgId       归属组织 ID（可为空）
     * @param kbId        所属知识库 ID（可为空）
     * @param docId       所属文档 ID
     * @param sessionId   所属会话 ID（可为空）
     * @param chunkIndex  切片序号
     * @param content     切片正文
     * @param metadata    JSONB 元数据字符串（父子分块使用，可为空）
     * @param embedding   pgvector 向量字面量（可为空）
     */
    record ChunkInsertParam(
            UUID id,
            String tenantId,
            UUID orgId,
            UUID kbId,
            UUID docId,
            UUID sessionId,
            int chunkIndex,
            String content,
            String metadata,
            String embedding
    ) {}

    /**
     * 向量检索参数对象（强制绑定租户与已授权范围）。
     *
     * @param tenantId       租户标识
     * @param userId         当前用户 ID（用于隔离会话临时附件）
     * @param queryVec       查询向量 pgvector 字面量
     * @param kbIds          已授权知识库 ID 过滤列表
     * @param docIds         已授权文档 ID 过滤列表
     * @param sessionId      会话 ID 过滤条件
     * @param candidateLimit 候选集上限
     */
    record VectorSearchParam(
            String tenantId,
            String userId,
            String queryVec,
            List<UUID> kbIds,
            List<UUID> docIds,
            UUID sessionId,
            int candidateLimit
    ) {}

    /**
     * 关键词全文检索参数对象（强制绑定租户与已授权范围）。
     *
     * @param tenantId       租户标识
     * @param userId         当前用户 ID（用于隔离会话临时附件）
     * @param query          检索关键词
     * @param likePattern    ILIKE 模糊匹配模式
     * @param kbIds          已授权知识库 ID 过滤列表
     * @param docIds         已授权文档 ID 过滤列表
     * @param sessionId      会话 ID 过滤条件
     * @param candidateLimit 候选集上限
     */
    record KeywordSearchParam(
            String tenantId,
            String userId,
            String query,
            String likePattern,
            List<UUID> kbIds,
            List<UUID> docIds,
            UUID sessionId,
            int candidateLimit
    ) {}

    /**
     * 查询指定文档的完整切片列表（含字符数、向量化状态及父子分块元信息，最多 500 条）。
     *
     * @param docId 文档 ID
     * @return 切片列表
     */
    @Select("""
            SELECT id, chunk_index, content, char_length(content) AS char_count,
                   (embedding IS NOT NULL) AS has_embedding,
                   COALESCE(metadata->>'chunkMode', 'STANDARD') AS chunk_mode,
                   (metadata->>'parentIndex')::int AS parent_index,
                   metadata->>'parentContent' AS parent_content,
                   created_at
            FROM retrieval.document_chunk
            WHERE doc_id = #{docId}
            ORDER BY chunk_index ASC
            LIMIT 500
            """)
    List<Map<String, Object>> selectChunksByDocId(@Param("docId") UUID docId);

    /**
     * 按知识库 ID 删除全部关联切片。
     *
     * @param kbId 知识库 ID
     */
    @Delete("DELETE FROM retrieval.document_chunk WHERE kb_id = #{kbId}")
    void deleteByKbId(@Param("kbId") UUID kbId);

    /**
     * 按文档 ID 删除全部关联切片。
     *
     * @param docId 文档 ID
     */
    @Delete("DELETE FROM retrieval.document_chunk WHERE doc_id = #{docId}")
    void deleteByDocId(@Param("docId") UUID docId);

    /**
     * 写入标准切片（含租户与组织隔离列、pgvector 向量与 tsvector 全文索引）。
     *
     * @param param 切片写入参数
     */
    @Insert("""
            INSERT INTO retrieval.document_chunk
                (id, tenant_id, org_id, kb_id, doc_id, session_id, chunk_index, content, embedding, content_tsv)
            VALUES (#{id}, #{tenantId}, #{orgId}, #{kbId}, #{docId}, #{sessionId}, #{chunkIndex}, #{content},
                    CAST(#{embedding} AS vector), to_tsvector('simple', #{content}))
            """)
    void insertStandardChunk(ChunkInsertParam param);

    /**
     * 写入父子分块切片（含租户与组织隔离列、JSONB 父块元数据、pgvector 向量与 tsvector 全文索引）。
     *
     * @param param 切片写入参数
     */
    @Insert("""
            INSERT INTO retrieval.document_chunk
                (id, tenant_id, org_id, kb_id, doc_id, session_id, chunk_index, content, metadata, embedding, content_tsv)
            VALUES (#{id}, #{tenantId}, #{orgId}, #{kbId}, #{docId}, #{sessionId}, #{chunkIndex}, #{content},
                    CAST(#{metadata} AS jsonb), CAST(#{embedding} AS vector), to_tsvector('simple', #{content}))
            """)
    void insertParentChildChunk(ChunkInsertParam param);

    /**
     * 执行 pgvector 语义向量召回（SQL 层强制租户与已授权范围隔离，严禁无条件全表召回）。
     *
     * @param param 向量检索参数
     * @return 候选切片列表
     */
    @Select("""
            <script>
            SELECT c.id::text AS chunk_id, d.id::text AS doc_id, d.file_name, c.chunk_index, c.content,
                   COALESCE(c.metadata->>'chunkMode', 'STANDARD') AS chunk_mode,
                   (c.metadata->>'parentIndex')::int AS parent_index,
                   c.metadata->>'parentContent' AS parent_content,
                   (1 - (c.embedding &lt;=&gt; CAST(#{queryVec} AS vector))) AS vec_score
            FROM retrieval.document_chunk c
            JOIN retrieval.document_file d ON c.doc_id = d.id
            WHERE c.tenant_id = #{tenantId}
              AND d.tenant_id = #{tenantId}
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
            ORDER BY c.embedding &lt;=&gt; CAST(#{queryVec} AS vector) ASC
            LIMIT #{candidateLimit}
            </script>
            """)
    List<Map<String, Object>> searchByVector(VectorSearchParam param);

    /**
     * 执行 tsvector + ILIKE 关键词全文召回（SQL 层强制租户与已授权范围隔离，严禁无条件全表召回）。
     *
     * @param param 关键词检索参数
     * @return 候选切片列表
     */
    @Select("""
            <script>
            SELECT c.id::text AS chunk_id, d.id::text AS doc_id, d.file_name, c.chunk_index, c.content,
                   COALESCE(c.metadata->>'chunkMode', 'STANDARD') AS chunk_mode,
                   (c.metadata->>'parentIndex')::int AS parent_index,
                   c.metadata->>'parentContent' AS parent_content,
                   (ts_rank_cd(c.content_tsv, plainto_tsquery('simple', #{query})) + word_similarity(#{query}, c.content)) AS kw_score
            FROM retrieval.document_chunk c
            JOIN retrieval.document_file d ON c.doc_id = d.id
            WHERE c.tenant_id = #{tenantId}
              AND d.tenant_id = #{tenantId}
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
              AND (c.content_tsv @@ plainto_tsquery('simple', #{query}) OR c.content ILIKE #{likePattern})
            ORDER BY kw_score DESC
            LIMIT #{candidateLimit}
            </script>
            """)
    List<Map<String, Object>> searchByKeyword(KeywordSearchParam param);
}
