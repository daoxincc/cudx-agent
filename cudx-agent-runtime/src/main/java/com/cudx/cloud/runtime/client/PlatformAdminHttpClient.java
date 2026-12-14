package com.cudx.cloud.runtime.client;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.dto.ModelRuntimeConfig;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

import java.util.UUID;

/**
 * 平台控制面服务（{@code cudx-platform-admin}）声明式 HTTP 接口客户端。
 */
@HttpExchange("http://cudx-platform-admin/api/v1/models/runtime")
public interface PlatformAdminHttpClient {

    /**
     * 根据模型 ID 获取指定模型的运行时配置。
     *
     * @param id 模型配置 ID
     * @return 包含模型运行时配置的统一响应对象
     */
    @GetExchange("/{id}")
    R<ModelRuntimeConfig> getRuntimeConfig(@PathVariable("id") UUID id);

    /**
     * 获取平台默认启用的模型运行时配置。
     *
     * @return 包含默认模型运行时配置的统一响应对象
     */
    @GetExchange("/default")
    R<ModelRuntimeConfig> getDefaultRuntimeConfig();
}
