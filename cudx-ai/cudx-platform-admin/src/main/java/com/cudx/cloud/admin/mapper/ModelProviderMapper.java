package com.cudx.cloud.admin.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.admin.entity.ModelProviderEntity;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * 模型供应商 MyBatis-Plus Mapper 接口。
 */
public interface ModelProviderMapper extends BaseMapper<ModelProviderEntity> {

    /**
     * 按租户查询所有模型供应商列表（API Key 已脱敏，按创建时间倒序）。
     *
     * @param tenantId 租户标识
     * @return 脱敏后的供应商列表
     */
    @Select("""
            SELECT id, name, provider_type, base_url, health_check_path,
                   CASE WHEN api_key IS NOT NULL AND api_key <> '' THEN '******' ELSE '' END AS api_key_masked,
                   timeout_ms, max_retries, enabled, health_status, last_checked_at, created_at, updated_at
            FROM platform_admin.model_provider
            WHERE tenant_id = #{tenantId}
            ORDER BY created_at DESC
            """)
    List<Map<String, Object>> selectMaskedProviders(@Param("tenantId") String tenantId);
}
