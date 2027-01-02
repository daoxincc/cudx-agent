package com.cudx.cloud.retrieval.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.retrieval.entity.DocumentFileEntity;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 文档原件 MyBatis-Plus Mapper 接口。
 */
public interface DocumentFileMapper extends BaseMapper<DocumentFileEntity> {

    /**
     * 按知识库 ID 查询文档清单（按创建时间倒序）。
     *
     * @param tenantId 租户标识
     * @param kbId 知识库 ID
     * @return 文档列表
     */
    @Select("""
            SELECT id, kb_id, session_id, file_name, file_type, file_size, file_object_id,
                   parse_status, chunk_count, error_message, created_at
            FROM retrieval.document_file
            WHERE tenant_id = #{tenantId} AND kb_id = #{kbId}
            ORDER BY created_at DESC
            """)
    List<Map<String, Object>> selectDocumentsByKbId(@Param("tenantId") String tenantId, @Param("kbId") UUID kbId);

    /**
     * 获取知识库级共享事务锁（允许同库并发登记新文档，与知识库删除排他锁互斥）。
     *
     * @param kbId 知识库主键 ID
     * @return 占位返回值
     */
    @Select("SELECT pg_advisory_xact_lock_shared(hashtext('kb_parent:' || CAST(#{kbId} AS text)))")
    String lockKbShared(@Param("kbId") UUID kbId);

    /**
     * 获取知识库级排他事务锁（删除知识库时阻止并发创建新文档）。
     *
     * @param kbId 知识库主键 ID
     * @return 占位返回值
     */
    @Select("SELECT pg_advisory_xact_lock(hashtext('kb_parent:' || CAST(#{kbId} AS text)))")
    String lockKbExclusive(@Param("kbId") UUID kbId);

    /**
     * 获取文档级排他事务锁（串行化文档删除与后台摄取写切片，防止残留无归属切片）。
     *
     * @param docId 文档主键 ID
     * @return 占位返回值
     */
    @Select("SELECT pg_advisory_xact_lock(hashtext('kb_doc:' || CAST(#{docId} AS text)))")
    String lockDocExclusive(@Param("docId") UUID docId);
}
