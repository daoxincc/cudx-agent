package com.cudx.cloud.retrieval.controller;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.retrieval.dto.UploadDocumentRequest;
import com.cudx.cloud.retrieval.service.KnowledgeBaseService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 知识库文档解析与切片管理 REST 控制器。
 */
@Tag(name = "知识库文档", description = "文档上传解析建索、切片详情查看与文档删除")
@RestController
@RequestMapping("/docs")
public class DocumentController {

    private final KnowledgeBaseService kbService;

    /**
     * 构造知识库文档管理控制器。
     *
     * @param kbService 知识库与混合检索服务
     */
    public DocumentController(KnowledgeBaseService kbService) {
        this.kbService = kbService;
    }

    /** 上传文档到指定知识库或会话临时附件（支持临时覆盖切块方案） */
    @Operation(summary = "上传文档并解析建索")
    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public R<Map<String, Object>> uploadDoc(
            @RequestPart("file") MultipartFile file,
            @ModelAttribute UploadDocumentRequest req) {
        return R.ok(kbService.uploadAndIndexDocument(file, req));
    }

    /** 基于统一文件服务已留存的 fileObjectId 触发文档解析建索（避免前端重复上传） */
    @Operation(summary = "基于已上传文件对象触发解析建索")
    @PostMapping("/ingest")
    public R<Map<String, Object>> ingestFromFileObject(@RequestBody UploadDocumentRequest req) {
        return R.ok(kbService.ingestFromFileObject(req));
    }

    /** 查看指定文档的完整切片列表 */
    @Operation(summary = "查看文档切片列表")
    @GetMapping("/{docId}/chunks")
    public R<List<Map<String, Object>>> listDocChunks(@PathVariable("docId") UUID docId) {
        return R.ok(kbService.listChunks(docId));
    }

    /** 删除指定文档及其切片 */
    @Operation(summary = "删除文档及切片")
    @RequirePermission({"kb:delete", "kb:manage"})
    @DeleteMapping("/{docId}")
    public R<Void> deleteDoc(@PathVariable("docId") UUID docId) {
        kbService.deleteDocument(docId);
        return R.ok();
    }
}
