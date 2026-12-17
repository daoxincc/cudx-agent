package com.cudx.cloud.admin.controller.internal;

import com.cudx.cloud.admin.service.ModelAdminService;
import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.api.admin.enums.ModelType;
import com.cudx.cloud.common.api.R;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * 模型治理内部服务控制器（仅供内网 {@code @HttpExchange} 调用，网关层已阻断外部访问）。
 */
@Hidden
@RestController
@RequestMapping("/api/v1/models/internal")
public class ModelInternalController {

    private final ModelAdminService modelAdminService;

    /**
     * 构造模型治理内部控制器。
     *
     * @param modelAdminService 模型管理业务服务
     */
    public ModelInternalController(ModelAdminService modelAdminService) {
        this.modelAdminService = modelAdminService;
    }

    /**
     * 供 Agent 运行时按租户获取默认启用的对话模型配置（含解密后的凭据）。
     *
     * @param tenantId 租户标识
     * @return 运行期模型配置
     */
    @GetMapping("/runtime/default")
    public R<ModelRuntimeConfig> getDefaultRuntimeConfig(@RequestParam("tenantId") String tenantId) {
        return R.ok(modelAdminService.resolveRuntimeConfig(null, tenantId));
    }

    /**
     * 供内部服务按租户与模型用途类型获取默认启用的模型配置（CHAT / EMBEDDING / RERANK）。
     *
     * @param modelType 模型用途类型
     * @param tenantId  租户标识
     * @return 运行期模型配置
     */
    @GetMapping("/runtime/default-by-type")
    public R<ModelRuntimeConfig> getDefaultRuntimeConfigByType(@RequestParam("modelType") String modelType,
                                                               @RequestParam("tenantId") String tenantId) {
        return R.ok(modelAdminService.resolveDefaultRuntimeConfigByType(ModelType.parseOrDefault(modelType), tenantId));
    }

    /**
     * 供 Agent 运行时按租户与模型 ID 获取指定模型配置（含解密后的凭据）。
     *
     * @param id       模型定义 ID
     * @param tenantId 租户标识
     * @return 运行期模型配置
     */
    @GetMapping("/runtime/{id}")
    public R<ModelRuntimeConfig> getRuntimeConfig(@PathVariable("id") UUID id,
                                                  @RequestParam("tenantId") String tenantId) {
        return R.ok(modelAdminService.resolveRuntimeConfig(id, tenantId));
    }
}
