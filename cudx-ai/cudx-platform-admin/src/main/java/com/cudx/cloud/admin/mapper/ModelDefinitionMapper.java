package com.cudx.cloud.admin.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.admin.entity.ModelDefinitionEntity;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 模型定义 MyBatis-Plus Mapper 接口。
 */
public interface ModelDefinitionMapper extends BaseMapper<ModelDefinitionEntity> {

    /**
     * 按租户查询所有模型定义并关联供应商基础信息（默认模型优先，按创建时间倒序）。
     *
     * @param tenantId 租户标识
     * @return 模型定义视图列表
     */
    @Select("""
            SELECT d.id, d.provider_id, p.name AS provider_name, p.provider_type, p.base_url,
                   d.model_name, d.display_name, d.model_type, d.supports_tool_calling,
                   d.supports_thinking, d.context_window, d.max_output_tokens, d.input_price_per_1k, d.output_price_per_1k,
                   d.cached_price_per_1k, d.currency, d.rate_limit_rpm, d.rate_limit_tpm,
                   d.is_default, d.enabled
            FROM platform_admin.model_definition d
            JOIN platform_admin.model_provider p ON d.provider_id = p.id
            WHERE d.tenant_id = #{tenantId} AND p.tenant_id = #{tenantId}
            ORDER BY d.is_default DESC, d.created_at DESC
            """)
    List<Map<String, Object>> selectModelsWithProvider(@Param("tenantId") String tenantId);

    /**
     * 按租户与模型定义 ID 查询启用状态的运行期模型配置行。
     *
     * @param tenantId          租户标识
     * @param modelDefinitionId 模型定义 ID
     * @return 匹配记录列表
     */
    @Select("""
            SELECT d.id, p.id AS provider_id, p.name AS provider_name, p.provider_type, p.base_url, p.api_key,
                   p.timeout_ms, p.max_retries,
                   d.model_name, d.display_name, d.model_type, d.supports_tool_calling, d.supports_thinking,
                   d.context_window, d.max_output_tokens, d.input_price_per_1k, d.output_price_per_1k, d.cached_price_per_1k, d.currency
            FROM platform_admin.model_definition d
            JOIN platform_admin.model_provider p ON d.provider_id = p.id
            WHERE d.tenant_id = #{tenantId} AND p.tenant_id = #{tenantId}
              AND d.id = #{modelDefinitionId} AND d.enabled = TRUE AND p.enabled = TRUE
            """)
    List<Map<String, Object>> selectRuntimeConfigById(@Param("tenantId") String tenantId,
                                                      @Param("modelDefinitionId") UUID modelDefinitionId);

    /**
     * 按租户与模型用途类型查询默认启用的运行期模型配置行。
     *
     * @param tenantId  租户标识
     * @param modelType 模型用途类型（CHAT / EMBEDDING / RERANK）
     * @return 默认模型配置列表（至多 1 条）
     */
    @Select("""
            SELECT d.id, p.id AS provider_id, p.name AS provider_name, p.provider_type, p.base_url, p.api_key,
                   p.timeout_ms, p.max_retries,
                   d.model_name, d.display_name, d.model_type, d.supports_tool_calling, d.supports_thinking,
                   d.context_window, d.max_output_tokens, d.input_price_per_1k, d.output_price_per_1k, d.cached_price_per_1k, d.currency
            FROM platform_admin.model_definition d
            JOIN platform_admin.model_provider p ON d.provider_id = p.id
            WHERE d.tenant_id = #{tenantId} AND p.tenant_id = #{tenantId}
              AND d.model_type = #{modelType} AND d.enabled = TRUE AND p.enabled = TRUE
            ORDER BY d.is_default DESC, d.created_at ASC
            LIMIT 1
            """)
    List<Map<String, Object>> selectDefaultRuntimeConfigByType(@Param("tenantId") String tenantId,
                                                               @Param("modelType") String modelType);
}
