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
@HttpExchange("/api/v1/models/runtime")
public interface PlatformAdminHttpClient {

    @GetExchange("/{id}")
    R<ModelRuntimeConfig> getRuntimeConfig(@PathVariable("id") UUID id);

    @GetExchange("/default")
    R<ModelRuntimeConfig> getDefaultRuntimeConfig();
}
