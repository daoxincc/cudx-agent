package com.cudx.cloud.retrieval.controller;

import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.retrieval.dto.DocumentPageQuery;
import com.cudx.cloud.retrieval.model.KbIngestionConfig;
import com.cudx.cloud.retrieval.model.KbRetrievalConfig;
import com.cudx.cloud.retrieval.service.KnowledgeBaseService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 知识库管理 REST 控制器。
 */
@Tag(name = "知识库管理", description = "知识库生命周期、摄取/检索策略配置与文档清单查询")
@RestController
@RequestMapping("/kb")
public class KnowledgeBaseController {

    private final KnowledgeBaseService kbService;

    /**
     * 构造知识库管理控制器。
     *
     * @param kbService 知识库与混合检索服务
     */
    public KnowledgeBaseController(KnowledgeBaseService kbService) {
        this.kbService = kbService;
    }

    /** 新建知识库请求体 */
    public record CreateKbRequest(
            String name,
            String description,
            UUID embeddingModelId,
            UUID rerankModelId,
            String chunkStrategy,
            String chunkDelimiter,
            Integer chunkSize,
            Integer chunkOverlap,
            KbIngestionConfig ingestionConfig,
            KbRetrievalConfig retrievalConfig
    ) {}

    /** 更新知识库切块、模型与检索策略配置请求体 */
    public record UpdateKbConfigRequest(
            UUID embeddingModelId,
            UUID rerankModelId,
            String chunkStrategy,
            String chunkDelimiter,
            Integer chunkSize,
            Integer chunkOverlap,
            KbIngestionConfig ingestionConfig,
            KbRetrievalConfig retrievalConfig
    ) {}

    /** 查询知识库列表 */
    @Operation(summary = "查询知识库列表")
    @GetMapping
    public R<List<Map<String, Object>>> listKbs() {
        return R.ok(kbService.listKnowledgeBases());
    }

    /** 新建知识库 */
    @Operation(summary = "新建知识库")
    @RequirePermission({"kb:create", "kb:manage"})
    @PostMapping
    public R<Map<String, Object>> createKb(@RequestBody CreateKbRequest req) {
        UUID id = kbService.createKnowledgeBase(new KnowledgeBaseService.CreateKbCommand(
                req.name(), req.description(), req.embeddingModelId(), req.rerankModelId(),
                req.chunkStrategy(), req.chunkDelimiter(), req.chunkSize(), req.chunkOverlap(),
                req.ingestionConfig(), req.retrievalConfig()));
        return R.ok(Map.of("id", id));
    }

    /** 更新知识库切块策略、模型与检索参数 */
    @Operation(summary = "更新知识库配置")
    @RequirePermission("kb:manage")
    @PatchMapping("/{id}/config")
    public R<Void> updateKbConfig(@PathVariable("id") UUID id, @RequestBody UpdateKbConfigRequest req) {
        kbService.updateKnowledgeBaseConfig(id, new KnowledgeBaseService.UpdateKbConfigCommand(
                req.embeddingModelId(), req.rerankModelId(), req.chunkStrategy(),
                req.chunkDelimiter(), req.chunkSize(), req.chunkOverlap(),
                req.ingestionConfig(), req.retrievalConfig()));
        return R.ok();
    }

    /** 删除知识库 */
    @Operation(summary = "删除知识库")
    @RequirePermission({"kb:delete", "kb:manage"})
    @DeleteMapping("/{id}")
    public R<Void> deleteKb(@PathVariable("id") UUID id) {
        kbService.deleteKnowledgeBase(id);
        return R.ok();
    }

    /** 查询指定知识库下的文档清单 */
    @Operation(summary = "查询知识库文档清单")
    @GetMapping("/{id}/docs")
    public R<List<Map<String, Object>>> listKbDocs(@PathVariable("id") UUID id) {
        return R.ok(kbService.listDocuments(id));
    }

    /** 分页查询指定知识库下的文档清单（支持文件名、解析状态与文件类型筛选） */
    @Operation(summary = "分页查询知识库文档清单")
    @GetMapping("/{id}/docs/page")
    public R<PageResult<Map<String, Object>>> pageKbDocs(
            @PathVariable("id") UUID id,
            @ModelAttribute DocumentPageQuery query) {
        return R.ok(kbService.pageDocuments(id, query));
    }
}
