package com.cudx.cloud.admin.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.admin.entity.EvalRunEntity;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 首版发布门禁评测记录 Mapper（Wave 1 G3）。
 */
@Mapper
public interface EvalRunMapper extends BaseMapper<EvalRunEntity> {

    /**
     * 显式将 {@code detail_json} 转为 JSONB 写入评测记录。
     */
    @Insert("""
            INSERT INTO platform_admin.eval_run (
                id, tenant_id, bundle_id, bundle_fingerprint,
                total_cases, passed_cases, pass_rate, threshold, passed,
                detail_json, created_by, created_at
            ) VALUES (
                #{run.id}, #{run.tenantId}, #{run.bundleId}, #{run.bundleFingerprint},
                #{run.totalCases}, #{run.passedCases}, #{run.passRate}, #{run.threshold}, #{run.passed},
                CAST(#{run.detailJson} AS jsonb), #{run.createdBy}, #{run.createdAt}
            )
            """)
    int insertWithJsonb(@Param("run") EvalRunEntity run);
}
