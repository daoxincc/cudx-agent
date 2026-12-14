package com.cudx.cloud.file.controller;

import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.file.dto.FileDownloadStream;
import com.cudx.cloud.api.file.dto.FileObjectVO;
import com.cudx.cloud.file.dto.FileQuery;
import com.cudx.cloud.file.dto.FileUploadCommand;
import com.cudx.cloud.file.dto.PresignDownloadResponse;
import com.cudx.cloud.file.dto.PresignUploadRequest;
import com.cudx.cloud.file.dto.PresignUploadResponse;
import com.cudx.cloud.file.service.FileStorageService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;

/**
 * 统一对象存储文件管理接口（基于 MinIO）。
 */
@Tag(name = "文件存储服务")
@RestController
@RequestMapping("/api/v1/files")
public class FileController {

    private final FileStorageService fileStorageService;

    /**
     * 构造文件存储控制器。
     *
     * @param fileStorageService 文件存储业务服务
     */
    public FileController(FileStorageService fileStorageService) {
        this.fileStorageService = fileStorageService;
    }

    /**
     * 服务端中转上传文件至 MinIO（适用于中小文件、头像、业务表单附件）。
     *
     * @param file    待上传文件
     * @param command 业务分类、访问级别等附加参数
     * @return 已上传的文件元数据
     */
    @Operation(summary = "中转上传文件")
    @RequirePermission("sys:file:upload")
    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public R<FileObjectVO> upload(
            @RequestPart("file") MultipartFile file,
            @ModelAttribute FileUploadCommand command
    ) {
        return R.ok(fileStorageService.upload(file, command));
    }

    /**
     * 申请 MinIO 预签名 PUT 直传地址（适用于大文件直传，支持同租户 SHA-256 秒传）。
     *
     * @param request 预签名上传申请参数
     * @return 预签名上传地址与文件 ID
     */
    @Operation(summary = "申请预签名直传地址")
    @RequirePermission("sys:file:upload")
    @PostMapping("/presign/upload")
    public R<PresignUploadResponse> createPresignedUpload(@RequestBody PresignUploadRequest request) {
        return R.ok(fileStorageService.createPresignedUpload(request));
    }

    /**
     * 确认前端预签名直传完成并激活文件元数据。
     *
     * @param id 文件主键 ID
     * @return 激活后的文件元数据
     */
    @Operation(summary = "确认预签名直传完成")
    @RequirePermission("sys:file:upload")
    @PostMapping("/{id}/confirm")
    public R<FileObjectVO> confirmPresignedUpload(@PathVariable UUID id) {
        return R.ok(fileStorageService.confirmPresignedUpload(id));
    }

    /**
     * 获取指定文件的 MinIO 临时 GET 预签名下载/预览链接。
     *
     * @param id            文件主键 ID
     * @param expirySeconds 有效期（秒，可选）
     * @return 预签名下载链接
     */
    @Operation(summary = "获取预签名下载链接")
    @RequirePermission("sys:file:download")
    @GetMapping("/{id}/presign-download")
    public R<PresignDownloadResponse> getPresignedDownloadUrl(
            @PathVariable UUID id,
            @RequestParam(required = false) Integer expirySeconds
    ) {
        return R.ok(fileStorageService.getPresignedDownloadUrl(id, expirySeconds));
    }

    /**
     * 通过服务端流式下载指定文件（自动附加 UTF-8 附件文件名响应头）。
     *
     * @param id 文件主键 ID
     * @return 文件二进制流响应
     */
    @Operation(summary = "流式下载文件")
    @RequirePermission("sys:file:download")
    @GetMapping("/{id}/download")
    public ResponseEntity<InputStreamResource> download(@PathVariable UUID id) {
        FileDownloadStream stream = fileStorageService.downloadStream(id);
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(stream.originalName(), StandardCharsets.UTF_8)
                .build();
        ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .contentType(parseMediaType(stream.contentType()));
        if (stream.sizeBytes() >= 0) {
            builder.contentLength(stream.sizeBytes());
        }
        return builder.body(new InputStreamResource(stream.inputStream()));
    }

    /**
     * 免登录流式访问公开级别（{@code PUBLIC}）的文件（如头像、公开图片预览）。
     *
     * @param id 文件主键 ID
     * @return 文件内联预览流响应
     */
    @Operation(summary = "公开文件免登录访问")
    @GetMapping("/public/{id}")
    public ResponseEntity<InputStreamResource> publicPreview(@PathVariable UUID id) {
        FileDownloadStream stream = fileStorageService.downloadPublicStream(id);
        ContentDisposition disposition = ContentDisposition.inline()
                .filename(stream.originalName(), StandardCharsets.UTF_8)
                .build();
        ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .cacheControl(CacheControl.maxAge(Duration.ofDays(1)).cachePublic())
                .contentType(parseMediaType(stream.contentType()));
        if (stream.sizeBytes() >= 0) {
            builder.contentLength(stream.sizeBytes());
        }
        return builder.body(new InputStreamResource(stream.inputStream()));
    }

    /**
     * 分页查询当前租户下的文件列表。
     *
     * @param query 分页与过滤条件
     * @return 文件分页结果
     */
    @Operation(summary = "分页查询文件列表")
    @RequirePermission("menu:system:files")
    @GetMapping
    public R<PageResult<FileObjectVO>> list(@ModelAttribute FileQuery query) {
        return R.ok(fileStorageService.pageFiles(query));
    }

    /**
     * 查询单个文件元数据详情。
     *
     * @param id 文件主键 ID
     * @return 文件元数据
     */
    @Operation(summary = "查询文件详情")
    @GetMapping("/{id}")
    public R<FileObjectVO> detail(@PathVariable UUID id) {
        return R.ok(fileStorageService.getFile(id));
    }

    /**
     * 删除指定文件（逻辑删除元数据并同步清理无引用的 MinIO 对象）。
     *
     * @param id 文件主键 ID
     * @return 操作结果
     */
    @Operation(summary = "删除文件")
    @RequirePermission("sys:file:delete")
    @DeleteMapping("/{id}")
    public R<Void> delete(@PathVariable UUID id) {
        fileStorageService.deleteFile(id);
        return R.ok();
    }

    /**
     * 安全解析 MIME 类型字符串，无法解析时回退至 {@code application/octet-stream}。
     *
     * @param contentType 原始 MIME 类型字符串
     * @return Spring {@link MediaType}
     */
    private MediaType parseMediaType(String contentType) {
        try {
            return MediaType.parseMediaType(contentType);
        } catch (Exception ignored) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
    }
}
