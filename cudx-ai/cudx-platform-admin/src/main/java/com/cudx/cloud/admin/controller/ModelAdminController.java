package com.cudx.cloud.admin.controller;

import com.cudx.cloud.admin.service.ModelAdminService;
import com.cudx.cloud.api.admin.enums.ModelType;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.RequirePermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 模型供应商与模型定义管理 REST 控制器。
 */
@Tag(name = "模型管理", description = "模型提供商与模型配置全生命周期治理")
@RestController
@RequestMapping("/models")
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

    /** 新增或编辑模型供应商请求体 */
    public record SaveProviderRequest(
            String name,
            String providerType,
            String baseUrl,
            String healthCheckPath,
            String apiKey,
            Integer timeoutMs,
            Integer maxRetries
    ) {}

    /**
     * 新增或编辑模型定义请求体。
     * 使用包装类型兼容 Jackson 3 默认的 FAIL_ON_NULL_FOR_PRIMITIVES 策略。
     */
    public record SaveModelRequest(
            UUID providerId,
            String modelName,
            String displayName,
            String modelType,
            Boolean supportsToolCalling,
            Boolean supportsThinking,
            Integer contextWindow,
            Integer maxOutputTokens,
            BigDecimal inputPricePer1k,
            BigDecimal outputPricePer1k,
            BigDecimal cachedPricePer1k,
            String currency,
            Integer rateLimitRpm,
            Integer rateLimitTpm,
            Boolean isDefault
    ) {}

    /** 切换启用状态请求体 */
    public record ToggleEnabledRequest(Boolean enabled) {}

    /** 批量导入勾选模型单条请求项（包装类型兼容 Jackson 3） */
    public record ImportModelItemRequest(
            String modelName,
            String displayName,
            String modelType,
            Boolean supportsToolCalling,
            Boolean supportsThinking
    ) {}

    /** 批量导入勾选模型请求体 */
    public record ImportModelsRequest(List<ImportModelItemRequest> models) {}

    /** 获取当前租户下所有模型供应商 */
    @Operation(summary = "查询模型供应商列表")
    @GetMapping("/providers")
    public R<List<Map<String, Object>>> listProviders() {
        return R.ok(modelAdminService.listProviders());
    }

    /** 新增模型供应商 */
    @Operation(summary = "新增模型供应商")
    @RequirePermission("model:manage")
    @PostMapping("/providers")
    public R<Map<String, Object>> createProvider(@RequestBody SaveProviderRequest req) {
        UUID id = modelAdminService.createProvider(toProviderCommand(req));
        return R.ok(Map.of("id", id));
    }

    /** 编辑模型供应商 */
    @Operation(summary = "编辑模型供应商")
    @RequirePermission("model:manage")
    @PutMapping("/providers/{id}")
    public R<Void> updateProvider(@PathVariable("id") UUID id, @RequestBody SaveProviderRequest req) {
        modelAdminService.updateProvider(id, toProviderCommand(req));
        return R.ok();
    }

    /** 切换模型供应商启用状态 */
    @Operation(summary = "切换模型供应商启用状态")
    @RequirePermission("model:manage")
    @PatchMapping("/providers/{id}/enabled")
    public R<Void> toggleProviderEnabled(@PathVariable("id") UUID id, @RequestBody ToggleEnabledRequest req) {
        modelAdminService.toggleProviderEnabled(id, Boolean.TRUE.equals(req.enabled()));
        return R.ok();
    }

    /** 探测模型供应商连通性 */
    @Operation(summary = "模型供应商连通性探活")
    @RequirePermission("model:manage")
    @PostMapping("/providers/{id}/test")
    public R<ModelAdminService.ProviderHealthResult> testProvider(@PathVariable("id") UUID id) {
        return R.ok(modelAdminService.testProviderConnection(id));
    }

    /** 删除模型供应商 */
    @Operation(summary = "删除模型供应商")
    @RequirePermission("model:manage")
    @DeleteMapping("/providers/{id}")
    public R<Void> deleteProvider(@PathVariable("id") UUID id) {
        modelAdminService.deleteProvider(id);
        return R.ok();
    }

    /** 一键同步指定本地 Ollama 供应商下已安装模型 */
    @Operation(summary = "同步本地模型列表")
    @RequirePermission("model:manage")
    @PostMapping("/providers/{id}/sync-ollama")
    public R<List<String>> syncOllama(@PathVariable("id") UUID id) {
        return R.ok(modelAdminService.syncOllamaModels(id));
    }

    /** 拉取指定供应商远程可用模型列表（支持 OpenAI 兼容协议与 Ollama） */
    @Operation(summary = "拉取供应商远程模型列表")
    @RequirePermission("model:manage")
    @GetMapping("/providers/{id}/remote-models")
    public R<List<ModelAdminService.RemoteModelItem>> fetchRemoteModels(@PathVariable("id") UUID id) {
        return R.ok(modelAdminService.fetchRemoteModels(id));
    }

    /** 批量导入用户勾选的远程模型定义 */
    @Operation(summary = "批量导入勾选的模型定义")
    @RequirePermission("model:manage")
    @PostMapping("/providers/{id}/import-models")
    public R<List<String>> importModels(
            @PathVariable("id") UUID id,
            @RequestBody ImportModelsRequest req
    ) {
        List<ModelAdminService.ImportModelCommand> commands = req == null || req.models() == null
                ? List.of()
                : req.models().stream()
                .map(item -> new ModelAdminService.ImportModelCommand(
                        item.modelName(),
                        item.displayName(),
                        ModelType.parseOrDefault(item.modelType()).name(),
                        !Boolean.FALSE.equals(item.supportsToolCalling()),
                        Boolean.TRUE.equals(item.supportsThinking())
                ))
                .toList();
        return R.ok(modelAdminService.importModels(id, commands));
    }

    /** 获取当前租户下所有模型定义 */
    @Operation(summary = "查询模型定义列表")
    @GetMapping("/definitions")
    public R<List<Map<String, Object>>> listModels() {
        return R.ok(modelAdminService.listModels());
    }

    /** 新增模型定义 */
    @Operation(summary = "新增模型定义")
    @RequirePermission("model:manage")
    @PostMapping("/definitions")
    public R<Map<String, Object>> createModel(@RequestBody SaveModelRequest req) {
        UUID id = modelAdminService.createModel(toModelCommand(req));
        return R.ok(Map.of("id", id));
    }

    /** 编辑模型定义 */
    @Operation(summary = "编辑模型定义")
    @RequirePermission("model:manage")
    @PutMapping("/definitions/{id}")
    public R<Void> updateModel(@PathVariable("id") UUID id, @RequestBody SaveModelRequest req) {
        modelAdminService.updateModel(id, toModelCommand(req));
        return R.ok();
    }

    /** 切换模型定义启用状态 */
    @Operation(summary = "切换模型启用状态")
    @RequirePermission("model:manage")
    @PatchMapping("/definitions/{id}/enabled")
    public R<Void> toggleModelEnabled(@PathVariable("id") UUID id, @RequestBody ToggleEnabledRequest req) {
        modelAdminService.toggleModelEnabled(id, Boolean.TRUE.equals(req.enabled()));
        return R.ok();
    }

    /** 将指定模型设为同用途默认模型 */
    @Operation(summary = "设为默认模型")
    @RequirePermission("model:manage")
    @PostMapping("/definitions/{id}/set-default")
    public R<Void> setDefaultModel(@PathVariable("id") UUID id) {
        modelAdminService.setDefaultModel(id);
        return R.ok();
    }

    /** 删除模型定义 */
    @Operation(summary = "删除模型定义")
    @RequirePermission("model:manage")
    @DeleteMapping("/definitions/{id}")
    public R<Void> deleteModel(@PathVariable("id") UUID id) {
        modelAdminService.deleteModel(id);
        return R.ok();
    }

    /**
     * 将请求体转换为供应商保存命令。
     *
     * @param req 模型供应商保存请求体
     * @return 模型供应商保存命令对象
     */
    private ModelAdminService.SaveProviderCommand toProviderCommand(SaveProviderRequest req) {
        return new ModelAdminService.SaveProviderCommand(
                req.name(), req.providerType(), req.baseUrl(), req.healthCheckPath(),
                req.apiKey(), req.timeoutMs(), req.maxRetries());
    }

    /**
     * 将请求体转换为模型保存命令。
     *
     * @param req 模型定义保存请求体
     * @return 模型定义保存命令对象
     */
    private ModelAdminService.SaveModelCommand toModelCommand(SaveModelRequest req) {
        String type = ModelType.parseOrDefault(req.modelType()).name();
        String display = (req.displayName() == null || req.displayName().isBlank()) ? req.modelName() : req.displayName();
        return new ModelAdminService.SaveModelCommand(
                req.providerId(),
                req.modelName(),
                display,
                type,
                !Boolean.FALSE.equals(req.supportsToolCalling()),
                Boolean.TRUE.equals(req.supportsThinking()),
                req.contextWindow(),
                req.maxOutputTokens(),
                req.inputPricePer1k(),
                req.outputPricePer1k(),
                req.cachedPricePer1k(),
                req.currency(),
                req.rateLimitRpm(),
                req.rateLimitTpm(),
                Boolean.TRUE.equals(req.isDefault())
        );
    }
}
