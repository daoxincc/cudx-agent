package com.cudx.cloud.admin.controller.internal;

import com.cudx.cloud.admin.service.PromptService;
import com.cudx.cloud.api.admin.dto.PromptRenderRequest;
import com.cudx.cloud.api.admin.dto.PromptRenderResult;
import com.cudx.cloud.api.admin.dto.PromptRuntimeConfig;
import com.cudx.cloud.common.api.R;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Prompt 工坊内部服务控制器（仅供内网 {@code @HttpExchange} 调用，网关层已阻断外部访问）。
 */
@Hidden
@RestController
@RequestMapping("/api/v1/prompts/internal")
public class PromptInternalController {

    private final PromptService promptService;

    /**
     * 构造 Prompt 工坊内部控制器。
     *
     * @param promptService Prompt 业务服务
     */
    public PromptInternalController(PromptService promptService) {
        this.promptService = promptService;
    }

    /**
     * 按租户与模板编码获取当前线上已发布版本配置。
     *
     * @param code     模板编码
     * @param tenantId 租户标识
     * @return Prompt 运行期配置快照
     */
    @GetMapping("/by-code/{code}")
    public R<PromptRuntimeConfig> getPublishedByCode(@PathVariable("code") String code,
                                                     @RequestParam("tenantId") String tenantId) {
        return R.ok(promptService.getPublishedByCode(code, tenantId));
    }

    /**
     * 按租户与版本 ID 获取指定不可变版本配置。
     *
     * @param versionId 版本 ID
     * @param tenantId  租户标识
     * @return Prompt 运行期配置快照
     */
    @GetMapping("/versions/{versionId}")
    public R<PromptRuntimeConfig> getByVersionId(@PathVariable("versionId") UUID versionId,
                                                 @RequestParam("tenantId") String tenantId) {
        return R.ok(promptService.getByVersionId(versionId, tenantId));
    }

    /**
     * 按模板编码或版本 ID 执行服务端变量渲染。
     *
     * @param request 渲染请求
     * @return 渲染结果
     */
    @PostMapping("/render")
    public R<PromptRenderResult> render(@RequestBody PromptRenderRequest request) {
        return R.ok(promptService.render(request));
    }
}
