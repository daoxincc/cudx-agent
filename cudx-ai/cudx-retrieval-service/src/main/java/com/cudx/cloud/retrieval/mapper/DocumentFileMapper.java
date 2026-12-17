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
     * @param kbId 知识库 ID
     * @return 文档列表
     */
    @Select("""
            SELECT id, kb_id, session_id, file_name, file_type, file_size, file_object_id,
                   parse_status, chunk_count, error_message, created_at
            FROM retrieval.document_file
            WHERE kb_id = #{kbId}
            ORDER BY created_at DESC
            """)
    List<Map<String, Object>> selectDocumentsByKbId(@Param("kbId") UUID kbId);
}
