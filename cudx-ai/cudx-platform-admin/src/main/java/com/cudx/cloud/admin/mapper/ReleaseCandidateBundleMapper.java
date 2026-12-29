package com.cudx.cloud.admin.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.admin.entity.ReleaseCandidateBundleEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.UUID;

/**
 * 不可变候选发布包 Mapper（Wave 1 G3）。
 */
@Mapper
public interface ReleaseCandidateBundleMapper extends BaseMapper<ReleaseCandidateBundleEntity> {

    /**
     * 行锁查询单条候选发布包（FOR UPDATE），防止并发评测、激活与回退竞态。
     */
    @Select("SELECT * FROM platform_admin.release_candidate_bundle WHERE id = #{id} FOR UPDATE")
    ReleaseCandidateBundleEntity lockByIdForUpdate(@Param("id") UUID id);

    /**
     * 查询指定试点当前最大包版本号。
     */
    @Select("""
            SELECT COALESCE(MAX(bundle_version), 0)
            FROM platform_admin.release_candidate_bundle
            WHERE tenant_id = #{tenantId} AND pilot_code = #{pilotCode}
            """)
    Integer selectMaxVersion(@Param("tenantId") String tenantId, @Param("pilotCode") String pilotCode);
}
