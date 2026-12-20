package com.cudx.cloud.api.admin.client;

import com.cudx.cloud.api.admin.dto.PromptRenderRequest;
import com.cudx.cloud.api.admin.dto.PromptRenderResult;
import com.cudx.cloud.api.admin.dto.PromptRuntimeConfig;
import com.cudx.cloud.common.api.R;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

import java.util.UUID;

/**
 * Prompt 工坊（{@code cudx-platform-admin}）声明式内部 HTTP 接口客户端。
 */
@HttpExchange("http://cudx-platform-admin/api/v1/prompts/internal")
public interface PromptInternalClient {

    /**
     * 按租户与模板编码查询当前线上已发布版本配置。
     *
     * @param code     模板唯一编码
     * @param tenantId 租户标识
     * @return Prompt 运行期配置快照
     */
    @GetExchange("/by-code/{code}")
    R<PromptRuntimeConfig> getPublishedByCode(@PathVariable("code") String code,
                                              @RequestParam("tenantId") String tenantId);

    /**
     * 按租户与不可变版本 ID 查询指定 Prompt 版本配置。
     *
     * @param versionId Prompt 版本 ID
     * @param tenantId  租户标识
     * @return Prompt 运行期配置快照
     */
    @GetExchange("/versions/{versionId}")
    R<PromptRuntimeConfig> getByVersionId(@PathVariable("versionId") UUID versionId,
                                          @RequestParam("tenantId") String tenantId);

    /**
     * 按编码或版本 ID 在控制面执行变量替换渲染并返回最终提示词与推理参数。
     *
     * @param request 渲染请求
     * @return 渲染结果
     */
    @PostExchange("/render")
    R<PromptRenderResult> render(@RequestBody PromptRenderRequest request);
}
