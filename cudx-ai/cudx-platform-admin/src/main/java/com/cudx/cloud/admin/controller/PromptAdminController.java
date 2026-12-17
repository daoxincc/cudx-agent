package com.cudx.cloud.admin.controller;

import com.cudx.cloud.admin.service.PromptService;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.RequirePermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Prompt 工坊与不可变版本管理 REST 控制器。
 */
@Tag(name = "Prompt 工坊", description = "提示词模板、变量渲染与不可变版本管理")
@RestController
@RequestMapping("/api/v1/prompts")
public class PromptAdminController {

    private final PromptService promptService;

    /**
     * 构造 Prompt 工坊控制器。
     *
     * @param promptService Prompt 业务服务
     */
    public PromptAdminController(PromptService promptService) {
        this.promptService = promptService;
    }

    /** 创建或编辑模板请求体 */
    public record SaveTemplateRequest(String code, String name, String category, String description) {}

    /** 新建版本请求体 */
    public record CreateVersionRequest(
            String systemPrompt,
            String userPromptTemplate,
            Map<String, Object> modelParams,
            String changeLog,
            Boolean publishImmediately
    ) {}

    /** 变量渲染预览请求体 */
    public record RenderPreviewRequest(
            String systemPrompt,
            String userPromptTemplate,
            Map<String, String> variables
    ) {}

    /** 查询 Prompt 模板列表 */
    @Operation(summary = "查询 Prompt 模板列表")
    @GetMapping
    public R<List<Map<String, Object>>> listTemplates(@RequestParam(value = "keyword", required = false) String keyword) {
        return R.ok(promptService.listTemplates(keyword));
    }

    /** 新建 Prompt 模板 */
    @Operation(summary = "新建 Prompt 模板")
    @RequirePermission("prompt:manage")
    @PostMapping
    public R<Map<String, Object>> createTemplate(@RequestBody SaveTemplateRequest req) {
        UUID id = promptService.createTemplate(new PromptService.SaveTemplateCommand(
                req.code(), req.name(), req.category(), req.description()));
        return R.ok(Map.of("id", id));
    }

    /** 编辑 Prompt 模板基础信息 */
    @Operation(summary = "编辑 Prompt 模板")
    @RequirePermission("prompt:manage")
    @PutMapping("/{id}")
    public R<Void> updateTemplate(@PathVariable("id") UUID id, @RequestBody SaveTemplateRequest req) {
        promptService.updateTemplate(id, new PromptService.SaveTemplateCommand(
                req.code(), req.name(), req.category(), req.description()));
        return R.ok();
    }

    /** 删除 Prompt 模板及其全部版本 */
    @Operation(summary = "删除 Prompt 模板")
    @RequirePermission("prompt:manage")
    @DeleteMapping("/{id}")
    public R<Void> deleteTemplate(@PathVariable("id") UUID id) {
        promptService.deleteTemplate(id);
        return R.ok();
    }

    /** 查询指定模板的全部历史版本 */
    @Operation(summary = "查询 Prompt 版本历史")
    @GetMapping("/{id}/versions")
    public R<List<Map<String, Object>>> listVersions(@PathVariable("id") UUID id) {
        return R.ok(promptService.listVersions(id));
    }

    /** 新建不可变版本（可选立即发布） */
    @Operation(summary = "新建 Prompt 版本")
    @RequirePermission("prompt:manage")
    @PostMapping("/{id}/versions")
    public R<Map<String, Object>> createVersion(@PathVariable("id") UUID id, @RequestBody CreateVersionRequest req) {
        UUID versionId = promptService.createVersion(id, new PromptService.CreateVersionCommand(
                req.systemPrompt(),
                req.userPromptTemplate(),
                req.modelParams(),
                req.changeLog(),
                Boolean.TRUE.equals(req.publishImmediately())
        ));
        return R.ok(Map.of("id", versionId));
    }

    /** 发布或回滚到指定版本 */
    @Operation(summary = "发布或回滚 Prompt 版本")
    @RequirePermission("prompt:manage")
    @PostMapping("/{id}/versions/{versionId}/publish")
    public R<Void> publishVersion(@PathVariable("id") UUID id, @PathVariable("versionId") UUID versionId) {
        promptService.publishVersion(id, versionId);
        return R.ok();
    }

    /** 在线变量渲染预览 */
    @Operation(summary = "在线变量渲染预览")
    @PostMapping("/preview")
    public R<Map<String, Object>> renderPreview(@RequestBody RenderPreviewRequest req) {
        return R.ok(promptService.renderPreview(req.systemPrompt(), req.userPromptTemplate(), req.variables()));
    }
}
