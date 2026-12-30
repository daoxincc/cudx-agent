package com.cudx.cloud.export.web;

import com.cudx.cloud.export.constant.ExportConstants;
import com.cudx.cloud.export.model.ExportFile;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Spring MVC 导出文件 HTTP 响应辅助工具类。
 */
public final class ExportResponseHelper {

    private static final String HEADER_X_CONTENT_TYPE_OPTIONS = "X-Content-Type-Options";
    private static final String NOSNIFF = "nosniff";

    /** 私有构造器，禁止外部实例化 */
    private ExportResponseHelper() {
    }

    /**
     * 将 {@link ExportFile} 封装为带标准 UTF-8 附件下载头的 {@link ResponseEntity}。
     *
     * @param exportFile 导出文件载荷
     * @return HTTP 附件下载响应实体
     */
    public static ResponseEntity<byte[]> toResponseEntity(ExportFile exportFile) {
        Objects.requireNonNull(exportFile, "exportFile must not be null");
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(exportFile.contentType()));
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename(exportFile.filename(), StandardCharsets.UTF_8)
                .build());
        headers.set(HEADER_X_CONTENT_TYPE_OPTIONS, NOSNIFF);
        return ResponseEntity.ok().headers(headers).body(exportFile.content());
    }

    /**
     * 预配置 {@link HttpServletResponse} 的 XLSX 附件下载头并返回输出流，用于大文件零拷贝流式导出。
     *
     * @param response HTTP 响应对象
     * @param filename 下载文件名（未带 {@code .xlsx} 后缀时自动补齐）
     * @return 响应输出流
     * @throws IOException 获取输出流失败时抛出
     */
    public static OutputStream prepareXlsxDownload(HttpServletResponse response, String filename) throws IOException {
        Objects.requireNonNull(response, "response must not be null");
        String safeName = (filename != null && !filename.isBlank()) ? filename.trim() : "export";
        if (!safeName.endsWith(ExportConstants.XLSX_EXTENSION)) {
            safeName = safeName + ExportConstants.XLSX_EXTENSION;
        }
        response.setContentType(ExportConstants.XLSX_CONTENT_TYPE);
        response.setHeader(
                HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment().filename(safeName, StandardCharsets.UTF_8).build().toString()
        );
        response.setHeader(HEADER_X_CONTENT_TYPE_OPTIONS, NOSNIFF);
        return response.getOutputStream();
    }
}
