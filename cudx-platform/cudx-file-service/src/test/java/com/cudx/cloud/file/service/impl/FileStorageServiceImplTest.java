package com.cudx.cloud.file.service.impl;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import com.cudx.cloud.api.file.dto.FileObjectVO;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.file.config.MinioProperties;
import com.cudx.cloud.file.dto.FileDownloadStream;
import com.cudx.cloud.file.dto.FileQuery;
import com.cudx.cloud.file.dto.FileUploadCommand;
import com.cudx.cloud.file.dto.PresignDownloadResponse;
import com.cudx.cloud.file.dto.PresignUploadRequest;
import com.cudx.cloud.file.dto.PresignUploadResponse;
import com.cudx.cloud.file.entity.FileObjectEntity;
import com.cudx.cloud.file.mapper.FileBizRelationMapper;
import com.cudx.cloud.file.mapper.FileObjectMapper;
import io.minio.BucketExistsArgs;
import io.minio.GetObjectArgs;
import io.minio.GetObjectResponse;
import io.minio.GetPresignedObjectUrlArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.StatObjectArgs;
import io.minio.StatObjectResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link FileStorageServiceImpl} 统一对象存储核心服务单元测试。
 */
@ExtendWith(MockitoExtension.class)
class FileStorageServiceImplTest {

    @Mock
    private MinioClient minioClient;
    @Mock
    private MinioClient minioPresignClient;
    @Mock
    private FileObjectMapper fileObjectMapper;
    @Mock
    private FileBizRelationMapper fileBizRelationMapper;

    private MinioProperties properties;
    private FileStorageServiceImpl service;
    private UUID orgId;

    @BeforeEach
    void setUp() {
        if (TableInfoHelper.getTableInfo(FileObjectEntity.class) == null) {
            TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), FileObjectEntity.class);
        }
        properties = new MinioProperties();
        properties.setDefaultBucket("cudx-files");
        properties.setAutoCreateBucket(true);
        properties.setMaxFileSizeMb(10L);
        properties.setPresignExpirySeconds(900);
        properties.setAllowedExtensions(List.of("png", "pdf", "txt"));
        service = new FileStorageServiceImpl(
                minioClient, minioPresignClient, properties, fileObjectMapper, fileBizRelationMapper);

        orgId = UUID.randomUUID();
        UserContextHolder.set(new UserContext(
                "u-1", "alice", "tenant-a", Set.of("ADMIN"), Set.of("*"),
                true, orgId.toString(), "ORG1", DataScopeType.ALL, Set.of(orgId.toString())));
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
    }

    @Test
    @DisplayName("中转上传应校验文件体积与后缀、自动建桶、清洗文件名并计算 SHA-256")
    void upload_validatesCreatesBucketAndPersistsMetadata() throws Exception {
        // 空文件拒绝
        assertThrows(BusinessException.class, () -> service.upload(null, null));
        MockMultipartFile emptyFile = new MockMultipartFile("file", "a.txt", "text/plain", new byte[0]);
        assertThrows(BusinessException.class, () -> service.upload(emptyFile, null));

        // 不允许的扩展名拒绝
        MockMultipartFile badExt = new MockMultipartFile("file", "hack.exe", "application/octet-stream", "x".getBytes(StandardCharsets.UTF_8));
        assertThrows(BusinessException.class, () -> service.upload(badExt, null));

        // 非法访问级别拒绝
        MockMultipartFile goodFile = new MockMultipartFile("file", "../../dir/avatar.PNG", "image/png", "hello-image".getBytes(StandardCharsets.UTF_8));
        FileUploadCommand badAccess = new FileUploadCommand();
        badAccess.setAccessLevel("SECRET");
        assertThrows(BusinessException.class, () -> service.upload(goodFile, badAccess));

        // 正常上传 + 自动建桶
        when(minioClient.bucketExists(any(BucketExistsArgs.class))).thenReturn(false);
        FileUploadCommand cmd = new FileUploadCommand();
        cmd.setBizType("avatar");
        cmd.setAccessLevel("public");
        cmd.setRemark(" 用户头像 ");

        FileObjectVO vo = service.upload(goodFile, cmd);
        assertEquals("avatar.PNG", vo.originalName());
        assertEquals("png", vo.extension());
        assertEquals("AVATAR", vo.bizType());
        assertEquals("PUBLIC", vo.accessLevel());
        assertEquals("READY", vo.uploadStatus());
        assertNotNull(vo.sha256());
        assertTrue(vo.publicUrl().startsWith("/api/v1/files/public/"));
        verify(minioClient).makeBucket(any(MakeBucketArgs.class));
        verify(minioClient).putObject(any(PutObjectArgs.class));
        verify(fileObjectMapper).insert(any(FileObjectEntity.class));

        // MinIO 写入失败应抛 500
        doThrow(new RuntimeException("disk full")).when(minioClient).putObject(any(PutObjectArgs.class));
        BusinessException ex = assertThrows(BusinessException.class, () -> service.upload(goodFile, cmd));
        assertEquals(500, ex.getCode());
    }

    @Test
    @DisplayName("预签名上传应支持同租户 SHA-256 秒传复用、生成直传 URL 并支持确认激活")
    void presignedUpload_instantUploadNormalAndConfirm() throws Exception {
        assertThrows(BusinessException.class, () -> service.createPresignedUpload(null));

        // 秒传命中：复用底层 objectKey，但为当前用户与当前组织独立新建元数据记录（不泄露原记录元数据）
        UUID foreignOrgId = UUID.randomUUID();
        FileObjectEntity existed = buildEntity(UUID.randomUUID(), "READY", "PRIVATE");
        existed.setOrgId(foreignOrgId);
        existed.setUploaderId("u-other");
        existed.setUploaderName("secret-owner");
        existed.setOriginalName("confidential-salary.pdf");
        Page<FileObjectEntity> hitPage = new Page<>(1, 1);
        hitPage.setRecords(List.of(existed));
        when(fileObjectMapper.selectPage(any(), any())).thenReturn(hitPage);
        when(fileObjectMapper.selectById(existed.getId())).thenReturn(existed);

        PresignUploadResponse instantRes = service.createPresignedUpload(
                new PresignUploadRequest("doc.pdf", "application/pdf", 1024L, "KB_DOC", "PRIVATE", "ABC123", "memo"));
        assertTrue(instantRes.instantHit());
        assertNotNull(instantRes.fileId());
        assertFalse(existed.getId().equals(instantRes.fileId()), "秒传必须生成独立文件元数据 ID");
        assertEquals(existed.getObjectKey(), instantRes.objectKey(), "秒传应复用已有对象键避免存储重复");
        assertNotNull(instantRes.file());
        assertEquals("doc.pdf", instantRes.file().originalName(), "不应泄露原上传者的文件名");
        assertEquals("alice", instantRes.file().uploaderName(), "应记录当前上传人而非原上传人");

        // 未命中秒传 -> 生成 PUT 预签名地址
        Page<FileObjectEntity> emptyPage = new Page<>(1, 1);
        emptyPage.setRecords(List.of());
        when(fileObjectMapper.selectPage(any(), any())).thenReturn(emptyPage);
        when(minioClient.bucketExists(any(BucketExistsArgs.class))).thenReturn(true);
        when(minioPresignClient.getPresignedObjectUrl(any(GetPresignedObjectUrlArgs.class)))
                .thenReturn("https://minio.local/presign-put");

        PresignUploadResponse normalRes = service.createPresignedUpload(
                new PresignUploadRequest("report.pdf", null, 2048L, null, null, "DEF456", null));
        assertFalse(normalRes.instantHit());
        assertEquals("https://minio.local/presign-put", normalRes.uploadUrl());
        verify(fileObjectMapper, org.mockito.Mockito.times(2)).insert(any(FileObjectEntity.class));

        // confirm: 已 READY 幂等返回
        when(fileObjectMapper.selectOne(any())).thenReturn(existed);
        assertEquals("READY", service.confirmPresignedUpload(existed.getId()).uploadStatus());

        // confirm: UPLOADING -> statObject 成功激活
        FileObjectEntity uploading = buildEntity(normalRes.fileId(), "UPLOADING", "PRIVATE");
        when(fileObjectMapper.selectOne(any())).thenReturn(uploading);
        StatObjectResponse stat = mock(StatObjectResponse.class);
        when(stat.size()).thenReturn(2048L);
        when(stat.contentType()).thenReturn("application/pdf");
        when(minioClient.statObject(any(StatObjectArgs.class))).thenReturn(stat);

        when(fileObjectMapper.update(argThat(update -> update.getSqlSet().contains("upload_status")
                && update.getSqlSet().contains("size_bytes") && !update.getSqlSet().contains("deleted")))).thenReturn(1);
        FileObjectVO confirmed = service.confirmPresignedUpload(uploading.getId());
        assertEquals("READY", confirmed.uploadStatus());
        assertEquals(2048L, confirmed.sizeBytes());
        assertEquals("application/pdf", confirmed.contentType());

        // confirm: statObject 失败抛 400
        uploading.setUploadStatus("UPLOADING");
        when(minioClient.statObject(any(StatObjectArgs.class))).thenThrow(new RuntimeException("not found"));
        assertThrows(BusinessException.class, () -> service.confirmPresignedUpload(uploading.getId()));
    }

    @Test
    @DisplayName("预签名下载、私密流下载、公开流下载、分页与删除应完整闭环")
    void downloadPageAndDelete() throws Exception {
        UUID fileId = UUID.randomUUID();
        FileObjectEntity readyEntity = buildEntity(fileId, "READY", "PUBLIC");
        when(fileObjectMapper.selectOne(any())).thenReturn(readyEntity);
        when(minioPresignClient.getPresignedObjectUrl(any(GetPresignedObjectUrlArgs.class)))
                .thenReturn("https://minio.local/presign-get");

        PresignDownloadResponse dlUrl = service.getPresignedDownloadUrl(fileId, 10);
        assertEquals(60, dlUrl.expirySeconds(), "低于最小有效期应自动钳位到 60 秒");
        assertEquals("https://minio.local/presign-get", dlUrl.downloadUrl());

        GetObjectResponse streamResp = mock(GetObjectResponse.class);
        when(minioClient.getObject(any(GetObjectArgs.class))).thenReturn(streamResp);
        FileDownloadStream privateStream = service.downloadStream(fileId);
        assertEquals("demo.txt", privateStream.originalName());

        FileDownloadStream publicStream = service.downloadPublicStream(fileId);
        assertEquals("text/plain", publicStream.contentType());

        assertThrows(BusinessException.class, () -> service.downloadPublicStream(null));

        // 未 READY 禁止访问
        readyEntity.setUploadStatus("UPLOADING");
        assertThrows(BusinessException.class, () -> service.downloadStream(fileId));
        readyEntity.setUploadStatus("READY");

        // 分页查询与详情
        Page<FileObjectEntity> mpPage = new Page<>(1, 20);
        mpPage.setRecords(List.of(readyEntity));
        mpPage.setTotal(1L);
        when(fileObjectMapper.selectPage(any(), any())).thenReturn(mpPage);
        FileQuery query = new FileQuery();
        query.setKeyword("demo");
        query.setBizType("GENERAL");
        query.setAccessLevel("PUBLIC");
        PageResult<FileObjectVO> pageRes = service.pageFiles(query);
        assertEquals(1L, pageRes.total());
        assertEquals(fileId, service.getFile(fileId).id());

        // 删除：仍有引用时不删 MinIO；无引用时删 MinIO
        when(fileObjectMapper.update(argThat(update -> update.getSqlSet().contains("deleted")
                && !update.getSqlSet().contains("upload_status")))).thenReturn(1);
        when(fileObjectMapper.selectCount(any())).thenReturn(1L);
        service.deleteFile(fileId);
        verify(minioClient, never()).removeObject(any(RemoveObjectArgs.class));

        when(fileObjectMapper.selectCount(any())).thenReturn(0L);
        service.deleteFile(fileId);
        verify(minioClient).removeObject(any(RemoveObjectArgs.class));
        verify(fileBizRelationMapper, org.mockito.Mockito.times(2)).delete(any());
    }

    @Test
    @DisplayName("禁止自动建桶且桶不存在、文件超限时应抛出业务异常")
    void bucketMissingAndOversizedFileRejected() throws Exception {
        properties.setAutoCreateBucket(false);
        properties.setMaxFileSizeMb(1L);
        when(minioClient.bucketExists(any(BucketExistsArgs.class))).thenReturn(false);

        PresignUploadRequest bigReq = new PresignUploadRequest("a.txt", "text/plain", 2L * 1024 * 1024, null, null, null, null);
        assertThrows(BusinessException.class, () -> service.createPresignedUpload(bigReq));

        MockMultipartFile smallFile = new MockMultipartFile("file", "ok.txt", "text/plain", "hi".getBytes(StandardCharsets.UTF_8));
        BusinessException ex = assertThrows(BusinessException.class, () -> service.upload(smallFile, null));
        assertEquals(500, ex.getCode());
        assertNotNull(service.getFile(buildAndStubEntity()));
    }

    private UUID buildAndStubEntity() {
        UUID id = UUID.randomUUID();
        FileObjectEntity entity = buildEntity(id, "READY", "PRIVATE");
        when(fileObjectMapper.selectOne(any())).thenReturn(entity);
        // 触发 getFile 覆盖 PRIVATE 无 publicUrl 分支，返回 null 仅用于占位验证
        assertNull(service.getFile(id).publicUrl());
        when(fileObjectMapper.selectOne(any())).thenReturn(null);
        assertThrows(BusinessException.class, () -> service.getFile(id));
        when(fileObjectMapper.selectOne(any())).thenReturn(entity);
        return id;
    }

    private FileObjectEntity buildEntity(UUID id, String status, String accessLevel) {
        FileObjectEntity entity = new FileObjectEntity();
        entity.setId(id);
        entity.setTenantId("tenant-a");
        entity.setOrgId(orgId);
        entity.setBucketName("cudx-files");
        entity.setObjectKey("tenant-a/general/2026/12/24/" + id + ".txt");
        entity.setOriginalName("demo.txt");
        entity.setExtension("txt");
        entity.setContentType("text/plain");
        entity.setSizeBytes(128L);
        entity.setBizType("GENERAL");
        entity.setAccessLevel(accessLevel);
        entity.setUploadStatus(status);
        entity.setUploaderId("u-1");
        entity.setUploaderName("alice");
        entity.setDeleted(false);
        return entity;
    }
}
