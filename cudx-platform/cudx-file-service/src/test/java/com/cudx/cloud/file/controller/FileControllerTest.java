package com.cudx.cloud.file.controller;

import com.cudx.cloud.api.file.dto.FileBizBatchQueryRequest;
import com.cudx.cloud.api.file.dto.FileBizBindRequest;
import com.cudx.cloud.api.file.dto.FileBizRelationVO;
import com.cudx.cloud.api.file.dto.FileBizUnbindRequest;
import com.cudx.cloud.api.file.dto.FileObjectVO;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.file.controller.internal.FileInternalController;
import com.cudx.cloud.file.controller.internal.FileObjectInternalController;
import com.cudx.cloud.file.dto.FileDownloadStream;
import com.cudx.cloud.file.dto.FileQuery;
import com.cudx.cloud.file.dto.FileShareLinkResponse;
import com.cudx.cloud.file.dto.FileUploadCommand;
import com.cudx.cloud.file.dto.PresignDownloadResponse;
import com.cudx.cloud.file.dto.PresignUploadRequest;
import com.cudx.cloud.file.dto.PresignUploadResponse;
import com.cudx.cloud.file.service.FileBizRelationService;
import com.cudx.cloud.file.service.FileStorageService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link FileController} 与 {@link FileInternalController} 控制器单元测试。
 */
@ExtendWith(MockitoExtension.class)
class FileControllerTest {

    @Mock
    private FileStorageService fileStorageService;
    @Mock
    private FileBizRelationService relationService;

    @Test
    @DisplayName("FileController 应正确委托文件上传、下载流、公开预览、分页与删除")
    void fileController_endpoints() {
        FileController controller = new FileController(fileStorageService);
        UUID id = UUID.randomUUID();
        FileObjectVO vo = new FileObjectVO(
                id, "default", "b", "k", "中文.txt", "txt", "text/plain", 5L,
                "sha", "GENERAL", "PUBLIC", "READY", "u1", "alice", null, "/api/v1/files/public/" + id, null, null);

        MockMultipartFile file = new MockMultipartFile("file", "a.txt", "text/plain", "hello".getBytes(StandardCharsets.UTF_8));
        when(fileStorageService.upload(any(), any())).thenReturn(vo);
        assertEquals(id, controller.upload(file, new FileUploadCommand()).data().id());

        PresignUploadResponse presignUp = new PresignUploadResponse(id, "b", "k", "http://u", 900, false, null);
        when(fileStorageService.createPresignedUpload(any())).thenReturn(presignUp);
        assertEquals("http://u", controller.createPresignedUpload(
                new PresignUploadRequest("a.txt", null, 5L, null, null, null, null)).data().uploadUrl());

        when(fileStorageService.confirmPresignedUpload(id)).thenReturn(vo);
        assertEquals(id, controller.confirmPresignedUpload(id).data().id());

        when(fileStorageService.getPresignedDownloadUrl(id, 300))
                .thenReturn(new PresignDownloadResponse(id, "a.txt", "http://dl", 300));
        assertEquals("http://dl", controller.getPresignedDownloadUrl(id, 300).data().downloadUrl());

        when(fileStorageService.downloadStream(id)).thenReturn(
                new FileDownloadStream(new ByteArrayInputStream("hello".getBytes(StandardCharsets.UTF_8)), "中文.txt", "invalid/mime/type", 5L));
        ResponseEntity<InputStreamResource> dlResp = controller.download(id);
        assertEquals(MediaType.APPLICATION_OCTET_STREAM, dlResp.getHeaders().getContentType());
        assertEquals(5L, dlResp.getHeaders().getContentLength());

        when(fileStorageService.downloadStream(id)).thenReturn(
                new FileDownloadStream(new ByteArrayInputStream("%PDF-1.4".getBytes(StandardCharsets.UTF_8)), "report.pdf", "application/octet-stream", 8L));
        ResponseEntity<InputStreamResource> previewResp = controller.preview(id);
        assertEquals(MediaType.APPLICATION_PDF, previewResp.getHeaders().getContentType());
        assertEquals("nosniff", previewResp.getHeaders().getFirst("X-Content-Type-Options"));
        assertNotNull(previewResp.getHeaders().getContentDisposition());
        assertEquals("inline", previewResp.getHeaders().getContentDisposition().getType());

        when(fileStorageService.downloadStream(id)).thenReturn(
                new FileDownloadStream(new ByteArrayInputStream("<script>alert(1)</script>".getBytes(StandardCharsets.UTF_8)), "xss.html", "text/html", 25L));
        ResponseEntity<InputStreamResource> htmlPreviewResp = controller.preview(id);
        assertEquals(MediaType.TEXT_PLAIN.getType(), htmlPreviewResp.getHeaders().getContentType().getType());
        assertEquals(MediaType.TEXT_PLAIN.getSubtype(), htmlPreviewResp.getHeaders().getContentType().getSubtype());

        when(fileStorageService.downloadPublicStream(id)).thenReturn(
                new FileDownloadStream(new ByteArrayInputStream("img".getBytes(StandardCharsets.UTF_8)), "a.png", "image/png", -1L));
        ResponseEntity<InputStreamResource> pubResp = controller.publicPreview(id);
        assertEquals(MediaType.IMAGE_PNG, pubResp.getHeaders().getContentType());
        assertEquals("nosniff", pubResp.getHeaders().getFirst("X-Content-Type-Options"));

        when(fileStorageService.createShareLink(id, 600)).thenReturn(
                new FileShareLinkResponse(id, "中文.txt", "/api/v1/files/share/abc12345678901234567890", 600, java.time.OffsetDateTime.now().plusSeconds(600)));
        assertEquals("/api/v1/files/share/abc12345678901234567890",
                controller.createShareLink(id, 600).data().shareUrl());

        when(fileStorageService.downloadSharedStream("abc12345678901234567890")).thenReturn(
                new FileDownloadStream(new ByteArrayInputStream("%PDF-1.4".getBytes(StandardCharsets.UTF_8)), "share.pdf", "application/octet-stream", 8L));
        ResponseEntity<InputStreamResource> shareResp = controller.sharedPreview("abc12345678901234567890");
        assertEquals(MediaType.APPLICATION_PDF, shareResp.getHeaders().getContentType());
        assertEquals("nosniff", shareResp.getHeaders().getFirst("X-Content-Type-Options"));
        assertEquals("no-store", shareResp.getHeaders().getCacheControl());

        when(fileStorageService.pageFiles(any())).thenReturn(PageResult.of(List.of(vo), 1L, 1, 20));
        assertEquals(1L, controller.list(new FileQuery()).data().total());

        when(fileStorageService.getFile(id)).thenReturn(vo);
        assertEquals(id, controller.detail(id).data().id());

        assertNotNull(controller.delete(id));
        verify(fileStorageService).deleteFile(id);
    }

    @Test
    @DisplayName("FileInternalController 应正确转发内部业务文件绑定、替换、解绑与批量查询")
    void fileInternalController_endpoints() {
        FileInternalController controller = new FileInternalController(relationService);
        FileBizBindRequest bindReq = new FileBizBindRequest("default", "ORDER", "1", "ATTACH", List.of(), "u1");
        when(relationService.bindFiles(bindReq)).thenReturn(List.of());
        assertEquals(0, controller.bindFiles(bindReq).data().size());

        when(relationService.replaceFiles(bindReq)).thenReturn(List.of());
        assertEquals(0, controller.replaceFiles(bindReq).data().size());

        FileBizUnbindRequest unbindReq = new FileBizUnbindRequest("default", "ORDER", "1", "ATTACH", List.of());
        when(relationService.unbindFiles(unbindReq)).thenReturn(3L);
        assertEquals(3L, controller.unbindFiles(unbindReq).data().get("removedCount"));

        when(relationService.listByBiz(any())).thenReturn(List.of());
        assertEquals(0, controller.listByBiz("ORDER", "1", "ATTACH", "default").data().size());

        FileBizBatchQueryRequest batchReq = new FileBizBatchQueryRequest("default", "ORDER", List.of("1"), "ATTACH");
        when(relationService.batchListByBizIds(batchReq)).thenReturn(Map.of("1", List.<FileBizRelationVO>of()));
        assertEquals(1, controller.batchListByBizIds(batchReq).data().size());
    }

    @Test
    @DisplayName("FileObjectInternalController 应正确返回同租户文件元数据与原始字节流")
    void fileObjectInternalController_endpoints() {
        FileObjectInternalController controller = new FileObjectInternalController(fileStorageService);
        UUID id = UUID.randomUUID();
        FileObjectVO vo = new FileObjectVO(
                id, "default", "b", "k", "doc.pdf", "pdf", "application/pdf", 7L,
                "sha", "KB_DOC", "PRIVATE", "READY", "u1", "alice", null, null, null, null);
        when(fileStorageService.getFile(id)).thenReturn(vo);
        assertEquals("doc.pdf", controller.getFile(id).data().originalName());

        byte[] expected = "%PDF-1.".getBytes(StandardCharsets.UTF_8);
        when(fileStorageService.downloadStream(id)).thenReturn(
                new FileDownloadStream(new ByteArrayInputStream(expected), "doc.pdf", "application/pdf", expected.length));
        ResponseEntity<byte[]> resp = controller.downloadBytes(id);
        assertEquals(MediaType.APPLICATION_OCTET_STREAM, resp.getHeaders().getContentType());
        assertEquals(expected.length, resp.getBody().length);
    }
}
