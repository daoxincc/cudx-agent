package com.cudx.cloud.admin.controller;

import com.cudx.cloud.api.admin.enums.ModelType;
import com.cudx.cloud.admin.service.ModelAdminService;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.common.security.RequirePermission;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 模型供应商与模型定义管理 REST 控制器。
 */
@Tag(name = "模型管理", description = "模型提供商与模型配置管理")
@RestController
@RequestMapping("/api/v1/models")
public class ModelAdminController {

    private final ModelAdminService modelAdminService;

    /**
     * 构造模型管理控制器。
     *
     * @param modelAdminService 模型管理业务服务
     */
    public ModelAdminController(ModelAdminService modelAdminService) {
        this.modelAdminService = modelAdminService;
    }

    /** 新增模型供应商请求体 */
    public record CreateProviderRequest(String name, String providerType, String baseUrl, String apiKey) {}

    /**
     * 新增模型定义请求体。
     * 使用包装类型 {@link Boolean} 兼容 Jackson 3 默认的 FAIL_ON_NULL_FOR_PRIMITIVES 策略。
     */
    public record CreateModelRequest(UUID providerId, String modelName, String displayName, String modelType,
                                     Boolean supportsToolCalling, Boolean supportsThinking, Boolean isDefault) {}

    /** 获取所有模型供应商 */
    @GetMapping("/providers")
    public R<List<Map<String, Object>>> listProviders() {
        return R.ok(modelAdminService.listProviders());
    }

    /** 新增模型供应商 */
    @RequirePermission("model:manage")
    @PostMapping("/providers")
    public R<Map<String, Object>> createProvider(@RequestBody CreateProviderRequest req) {
        UUID id = modelAdminService.createProvider(req.name(), req.providerType(), req.baseUrl(), req.apiKey());
        return R.ok(Map.of("id", id));
    }

    /** 删除模型供应商 */
    @RequirePermission("model:manage")
    @DeleteMapping("/providers/{id}")
    public R<Void> deleteProvider(@PathVariable("id") UUID id) {
        modelAdminService.deleteProvider(id);
        return R.ok();
    }

    /** 一键同步指定 Ollama 供应商下的本地已安装模型 */
    @RequirePermission("model:manage")
    @PostMapping("/providers/{id}/sync-ollama")
    public R<List<String>> syncOllama(@PathVariable("id") UUID id) {
        return R.ok(modelAdminService.syncOllamaModels(id));
    }

    /** 获取所有模型定义 */
    @GetMapping("/definitions")
    public R<List<Map<String, Object>>> listModels() {
        return R.ok(modelAdminService.listModels());
    }

    /** 新增模型定义 */
    @RequirePermission("model:manage")
    @PostMapping("/definitions")
    public R<Map<String, Object>> createModel(@RequestBody CreateModelRequest req) {
        String type = ModelType.parseOrDefault(req.modelType()).name();
        String display = (req.displayName() == null || req.displayName().isBlank()) ? req.modelName() : req.displayName();
        UUID id = modelAdminService.createModel(new ModelAdminService.CreateModelCommand(
                req.providerId(), req.modelName(), display, type,
                !Boolean.FALSE.equals(req.supportsToolCalling()),
                Boolean.TRUE.equals(req.supportsThinking()),
                Boolean.TRUE.equals(req.isDefault())
        ));
        return R.ok(Map.of("id", id));
    }

    /** 删除模型定义 */
    @RequirePermission("model:manage")
    @DeleteMapping("/definitions/{id}")
    public R<Void> deleteModel(@PathVariable("id") UUID id) {
        modelAdminService.deleteModel(id);
        return R.ok();
    }

    /** 供 Agent 运行时获取默认对话模型配置 */
    @GetMapping("/runtime/default")
    public R<ModelRuntimeConfig> getDefaultRuntimeConfig() {
        return R.ok(modelAdminService.resolveRuntimeConfig(null));
    }

    /** 供 Agent 运行时按 ID 获取指定模型配置 */
    @GetMapping("/runtime/{id}")
    public R<ModelRuntimeConfig> getRuntimeConfig(@PathVariable("id") UUID id) {
        return R.ok(modelAdminService.resolveRuntimeConfig(id));
    }
}
