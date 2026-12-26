package com.cudx.cloud.file.controller.internal;

import com.cudx.cloud.api.file.dto.FileObjectVO;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.file.enums.FileErrorCode;
import com.cudx.cloud.file.dto.FileDownloadStream;
import com.cudx.cloud.file.service.FileStorageService;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;

/**
 * 文件对象内部读取接口控制器（仅供微服务内网 {@code @HttpExchange} 调用，网关已拦截 {@code /api/v1/files/internal/**}）。
 */
@Hidden
@RestController
@RequestMapping("/files/internal/objects")
public class FileObjectInternalController {

    private final FileStorageService fileStorageService;

    /**
     * 构造文件对象内部控制器。
     *
     * @param fileStorageService 文件存储业务服务
     */
    public FileObjectInternalController(FileStorageService fileStorageService) {
        this.fileStorageService = fileStorageService;
    }

    /**
     * 查询同租户文件元数据。
     *
     * @param id 文件主键 ID
     * @return 文件元数据
     */
    @GetMapping("/{id}")
    public R<FileObjectVO> getFile(@PathVariable UUID id) {
        return R.ok(fileStorageService.getFile(id));
    }

    /**
     * 读取已就绪文件的原始字节流，供内部服务（如知识库解析）消费。
     *
     * @param id 文件主键 ID
     * @return 文件原始字节响应
     */
    @GetMapping(value = "/{id}/bytes", produces = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    public ResponseEntity<byte[]> downloadBytes(@PathVariable UUID id) {
        FileDownloadStream stream = fileStorageService.downloadStream(id);
        try (InputStream in = stream.inputStream()) {
            byte[] bytes = in.readAllBytes();
            return ResponseEntity.ok()
                    .contentType(MediaType.APPLICATION_OCTET_STREAM)
                    .contentLength(bytes.length)
                    .body(bytes);
        } catch (IOException ex) {
            // 读取文件字节流失败: {0}
            throw BusinessException.of(FileErrorCode.READ_BYTES_FAILED, ex.getMessage());
        }
    }
}
