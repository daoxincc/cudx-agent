package com.cudx.cloud.api.admin.client;

import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.common.api.R;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

import java.util.UUID;

/**
 * 平台模型治理服务（{@code cudx-platform-admin}）声明式内部 HTTP 接口客户端。
 */
@HttpExchange("http://cudx-platform-admin/api/v1/models/internal")
public interface PlatformAdminClient {

    /**
     * 根据模型 ID 与租户标识获取指定模型的运行时配置。
     *
     * @param id       模型配置 ID
     * @param tenantId 租户标识
     * @return 包含模型运行时配置的统一响应对象
     */
    @GetExchange("/runtime/{id}")
    R<ModelRuntimeConfig> getRuntimeConfig(@PathVariable("id") UUID id,
                                           @RequestParam("tenantId") String tenantId);

    /**
     * 获取指定租户默认启用的模型运行时配置。
     *
     * @param tenantId 租户标识
     * @return 包含默认模型运行时配置的统一响应对象
     */
    @GetExchange("/runtime/default")
    R<ModelRuntimeConfig> getDefaultRuntimeConfig(@RequestParam("tenantId") String tenantId);

    /**
     * 按模型用途类型与租户标识获取默认启用的模型运行时配置（CHAT / EMBEDDING / RERANK）。
     *
     * @param modelType 模型用途类型
     * @param tenantId  租户标识
     * @return 包含对应用途默认模型运行时配置的统一响应对象
     */
    @GetExchange("/runtime/default-by-type")
    R<ModelRuntimeConfig> getDefaultRuntimeConfigByType(@RequestParam("modelType") String modelType,
                                                        @RequestParam("tenantId") String tenantId);

    /**
     * 按不可变模型配置快照 ID 与租户标识获取历史冻结的运行时配置（含解密后凭据，仅限内网运行时调用）。
     *
     * @param snapshotId 模型配置快照 ID
     * @param tenantId   租户标识
     * @return 历史不可变模型运行时配置
     */
    @GetExchange("/snapshots/{snapshotId}/runtime")
    R<ModelRuntimeConfig> getRuntimeConfigBySnapshot(@PathVariable("snapshotId") UUID snapshotId,
                                                     @RequestParam("tenantId") String tenantId);
}
