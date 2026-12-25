package com.cudx.cloud.file.controller;

import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.file.dto.FileDownloadStream;
import com.cudx.cloud.api.file.dto.FileObjectVO;
import com.cudx.cloud.file.dto.FileQuery;
import com.cudx.cloud.file.dto.FileShareLinkResponse;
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
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 统一对象存储文件管理接口（基于 MinIO）。
 */
@Tag(name = "文件存储服务")
@RestController
@RequestMapping("/files")
public class FileController {

    private static final String HEADER_CONTENT_TYPE_OPTIONS = "X-Content-Type-Options";
    private static final String CONTENT_TYPE_OPTIONS_NOSNIFF = "nosniff";
    private static final Duration PRIVATE_PREVIEW_CACHE = Duration.ofMinutes(5);
    private static final Map<String, String> PREVIEW_MIME_BY_EXT = Map.ofEntries(
            Map.entry("pdf", "application/pdf"),
            Map.entry("png", "image/png"),
            Map.entry("jpg", "image/jpeg"),
            Map.entry("jpeg", "image/jpeg"),
            Map.entry("gif", "image/gif"),
            Map.entry("webp", "image/webp"),
            Map.entry("svg", "image/svg+xml"),
            Map.entry("bmp", "image/bmp"),
            Map.entry("md", "text/markdown; charset=UTF-8"),
            Map.entry("markdown", "text/markdown; charset=UTF-8"),
            Map.entry("txt", "text/plain; charset=UTF-8"),
            Map.entry("log", "text/plain; charset=UTF-8"),
            Map.entry("csv", "text/csv; charset=UTF-8"),
            Map.entry("json", "application/json; charset=UTF-8"),
            Map.entry("xml", "application/xml; charset=UTF-8"),
            Map.entry("yaml", "text/plain; charset=UTF-8"),
            Map.entry("yml", "text/plain; charset=UTF-8"),
            Map.entry("html", "text/plain; charset=UTF-8"),
            Map.entry("htm", "text/plain; charset=UTF-8"),
            Map.entry("mp3", "audio/mpeg"),
            Map.entry("wav", "audio/wav"),
            Map.entry("ogg", "audio/ogg"),
            Map.entry("m4a", "audio/mp4"),
            Map.entry("mp4", "video/mp4"),
            Map.entry("webm", "video/webm"),
            Map.entry("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
            Map.entry("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
    );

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
     * 通过服务端流式内联预览指定文件（携带多租户鉴权、{@code Content-Disposition: inline} 与防嗅探响应头）。
     *
     * @param id 文件主键 ID
     * @return 文件内联预览流响应
     */
    @Operation(summary = "流式预览文件")
    @RequirePermission("sys:file:download")
    @GetMapping("/{id}/preview")
    public ResponseEntity<InputStreamResource> preview(@PathVariable UUID id) {
        FileDownloadStream stream = fileStorageService.downloadStream(id);
        ContentDisposition disposition = ContentDisposition.inline()
                .filename(stream.originalName(), StandardCharsets.UTF_8)
                .build();
        ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header(HEADER_CONTENT_TYPE_OPTIONS, CONTENT_TYPE_OPTIONS_NOSNIFF)
                .cacheControl(CacheControl.maxAge(PRIVATE_PREVIEW_CACHE).cachePrivate())
                .contentType(resolvePreviewMediaType(stream.contentType(), stream.originalName()));
        if (stream.sizeBytes() >= 0) {
            builder.contentLength(stream.sizeBytes());
        }
        return builder.body(new InputStreamResource(stream.inputStream()));
    }

    /**
     * 生成指定文件的同源临时分享链接（默认 15 分钟有效，无需登录即可经网关安全访问）。
     *
     * @param id            文件主键 ID
     * @param expirySeconds 有效期（秒，可选，默认 900 秒）
     * @return 同源临时分享链接响应
     */
    @Operation(summary = "生成同源临时分享链接")
    @RequirePermission("sys:file:download")
    @PostMapping("/{id}/share-link")
    public R<FileShareLinkResponse> createShareLink(
            @PathVariable UUID id,
            @RequestParam(required = false) Integer expirySeconds
    ) {
        return R.ok(fileStorageService.createShareLink(id, expirySeconds));
    }

    /**
     * 通过短期分享票据免登录流式访问文件（由网关白名单放行，强制防嗅探与禁缓存）。
     *
     * @param ticket 短期分享票据
     * @return 文件内联预览流响应
     */
    @Operation(summary = "临时分享链接免登录访问")
    @GetMapping("/share/{ticket}")
    public ResponseEntity<InputStreamResource> sharedPreview(@PathVariable String ticket) {
        FileDownloadStream stream = fileStorageService.downloadSharedStream(ticket);
        ContentDisposition disposition = ContentDisposition.inline()
                .filename(stream.originalName(), StandardCharsets.UTF_8)
                .build();
        ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header(HEADER_CONTENT_TYPE_OPTIONS, CONTENT_TYPE_OPTIONS_NOSNIFF)
                .cacheControl(CacheControl.noStore())
                .contentType(resolvePreviewMediaType(stream.contentType(), stream.originalName()));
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
                .header(HEADER_CONTENT_TYPE_OPTIONS, CONTENT_TYPE_OPTIONS_NOSNIFF)
                .cacheControl(CacheControl.maxAge(Duration.ofDays(1)).cachePublic())
                .contentType(resolvePreviewMediaType(stream.contentType(), stream.originalName()));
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
     * 推断在线预览使用的安全 MIME 类型。
     * <p>
     * 针对 HTML/HTM 强制降级为纯文本以规避脚本执行风险；当原始 MIME 缺失或为通用二进制流时按文件后缀补全。
     *
     * @param contentType  存储记录中的原始 MIME 类型
     * @param originalName 原始文件名
     * @return 预览使用的 {@link MediaType}
     */
    private MediaType resolvePreviewMediaType(String contentType, String originalName) {
        String ext = extractExtension(originalName);
        if ("html".equals(ext) || "htm".equals(ext)) {
            return parseMediaType("text/plain; charset=UTF-8");
        }
        MediaType parsed = parseMediaType(contentType);
        if (MediaType.TEXT_HTML.isCompatibleWith(parsed)) {
            return parseMediaType("text/plain; charset=UTF-8");
        }
        if (!MediaType.APPLICATION_OCTET_STREAM.equals(parsed)) {
            return parsed;
        }
        String inferred = PREVIEW_MIME_BY_EXT.get(ext);
        return inferred != null ? parseMediaType(inferred) : MediaType.APPLICATION_OCTET_STREAM;
    }

    /**
     * 提取小写文件扩展名（不含前导点号）。
     *
     * @param filename 原始文件名
     * @return 小写扩展名，不存在时返回空字符串
     */
    private String extractExtension(String filename) {
        if (filename == null) {
            return "";
        }
        int dot = filename.lastIndexOf('.');
        if (dot < 0 || dot >= filename.length() - 1) {
            return "";
        }
        return filename.substring(dot + 1).trim().toLowerCase(Locale.ROOT);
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
