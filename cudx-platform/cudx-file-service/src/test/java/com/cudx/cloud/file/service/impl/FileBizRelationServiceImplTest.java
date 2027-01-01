package com.cudx.cloud.file.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.cudx.cloud.api.file.dto.FileBizBatchQueryRequest;
import com.cudx.cloud.api.file.dto.FileBizBindRequest;
import com.cudx.cloud.api.file.dto.FileBizRelationVO;
import com.cudx.cloud.api.file.dto.FileBizUnbindRequest;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.file.dto.FileBizQueryRequest;
import com.cudx.cloud.file.entity.FileBizRelationEntity;
import com.cudx.cloud.file.entity.FileObjectEntity;
import com.cudx.cloud.file.mapper.FileBizRelationMapper;
import com.cudx.cloud.file.mapper.FileObjectMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.type.ObjectTypeHandler;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link FileBizRelationServiceImpl} 文件与业务单据关联管理单元测试。
 */
@ExtendWith(MockitoExtension.class)
class FileBizRelationServiceImplTest {

    @Mock
    private FileBizRelationMapper relationMapper;
    @Mock
    private FileObjectMapper fileObjectMapper;

    private FileBizRelationServiceImpl service;

    @BeforeAll
    static void initMybatisLambdaCache() {
        MybatisConfiguration config = new MybatisConfiguration();
        config.getTypeHandlerRegistry().register(UUID.class, ObjectTypeHandler.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), FileObjectEntity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), FileBizRelationEntity.class);
    }

    @BeforeEach
    void setUp() {
        service = new FileBizRelationServiceImpl(relationMapper, fileObjectMapper);
    }

    @Test
    @DisplayName("增量绑定文件应校验参数、校验文件存在性、去重并顺延排序号")
    void bindFiles_deduplicatesAndAppends() {
        assertThrows(BusinessException.class, () -> service.bindFiles(
                new FileBizBindRequest("default", "", "b1", null, List.of(), "u1")));
        assertThrows(BusinessException.class, () -> service.bindFiles(
                new FileBizBindRequest("default", "ORDER", "", null, List.of(), "u1")));

        // 空文件列表直接查询返回
        when(relationMapper.selectList(any())).thenReturn(List.of());
        assertTrue(service.bindFiles(new FileBizBindRequest("default", "ORDER", "b1", null, List.of(), "u1")).isEmpty());

        UUID f1 = UUID.randomUUID();
        UUID f2 = UUID.randomUUID();
        FileObjectEntity obj1 = buildFile(f1, "PUBLIC");
        FileObjectEntity obj2 = buildFile(f2, "PRIVATE");

        // 缺少文件时抛 404
        when(fileObjectMapper.selectList(any())).thenReturn(List.of(obj1));
        assertThrows(BusinessException.class, () -> service.bindFiles(
                new FileBizBindRequest("default", "ORDER", "b1", "ATTACH", List.of(f1, f2), "u1")));

        // 正常增量绑定（f1 已存在，仅插入 f2）
        FileBizRelationEntity existingRel = buildRel("ORDER", "b1", "ATTACH", f1, 2);
        FileBizRelationEntity newRel = buildRel("ORDER", "b1", "ATTACH", f2, 3);
        when(fileObjectMapper.selectList(any())).thenReturn(List.of(obj1, obj2));
        when(relationMapper.selectList(any())).thenReturn(List.of(existingRel), List.of(existingRel, newRel));

        List<FileBizRelationVO> result = service.bindFiles(
                new FileBizBindRequest("default", "order", "b1", "attach", List.of(f1, f2, f2), "u1"));
        assertEquals(2, result.size());
        assertNotNull(result.get(0).file().publicUrl());
        assertNull(result.get(1).file().publicUrl());
        var inserted = ArgumentCaptor.forClass(FileBizRelationEntity.class);
        verify(relationMapper).insert(inserted.capture());
        var row = inserted.getValue();
        assertEquals("default", row.getTenantId());
        assertEquals("ORDER", row.getBizType());
        assertEquals("b1", row.getBizId());
        assertEquals("ATTACH", row.getBizField());
        assertEquals(f2, row.getFileId());
        assertEquals(3, row.getSortOrder());
        assertEquals("u1", row.getCreatedBy());
    }

    @Test
    @DisplayName("全量替换与解绑应先删后建并支持按槽位和文件集合过滤")
    void replaceAndUnbindFiles() {
        UUID f1 = UUID.randomUUID();
        FileObjectEntity obj1 = buildFile(f1, "PRIVATE");
        FileBizRelationEntity rel1 = buildRel("ORDER", "b1", "DEFAULT", f1, 0);

        when(fileObjectMapper.selectList(any())).thenReturn(List.of(obj1));
        when(relationMapper.selectList(any())).thenReturn(List.of(rel1));

        List<FileBizRelationVO> replaced = service.replaceFiles(
                new FileBizBindRequest(null, "ORDER", "b1", null, List.of(f1), "u1"));
        assertEquals(1, replaced.size());
        var order = inOrder(relationMapper);
        var replacement = ArgumentCaptor.forClass(FileBizRelationEntity.class);
        order.verify(relationMapper).delete(any());
        order.verify(relationMapper).insert(replacement.capture());
        assertEquals(f1, replacement.getValue().getFileId());
        assertEquals("DEFAULT", replacement.getValue().getBizField());
        assertEquals(0, replacement.getValue().getSortOrder());

        when(relationMapper.delete(any())).thenReturn(2);
        long removed = service.unbindFiles(new FileBizUnbindRequest("default", "ORDER", "b1", "ATTACH", List.of(f1)));
        assertEquals(2L, removed);
    }

    @Test
    @DisplayName("批量按业务单据 ID 查询应按 bizId 分组并自动过滤已删除文件")
    void batchListByBizIds_groupsAndFiltersDeletedFiles() {
        assertTrue(service.batchListByBizIds(new FileBizBatchQueryRequest("default", "ORDER", List.of(), null)).isEmpty());

        UUID f1 = UUID.randomUUID();
        UUID deletedFileId = UUID.randomUUID();
        FileBizRelationEntity rel1 = buildRel("ORDER", "b1", "ATTACH", f1, 0);
        FileBizRelationEntity relDeleted = buildRel("ORDER", "b2", "ATTACH", deletedFileId, 0);

        when(relationMapper.selectList(any())).thenReturn(List.of(rel1, relDeleted));
        when(fileObjectMapper.selectList(any())).thenReturn(List.of(buildFile(f1, "PUBLIC")));

        Map<String, List<FileBizRelationVO>> grouped = service.batchListByBizIds(
                new FileBizBatchQueryRequest("default", "ORDER", List.of("b1", "b2", "b1", " "), "ATTACH"));
        assertEquals(2, grouped.size());
        assertEquals(1, grouped.get("b1").size());
        assertTrue(grouped.get("b2").isEmpty(), "已删除文件对应的关联记录应被自动过滤");

        List<FileBizRelationVO> single = service.listByBiz(new FileBizQueryRequest("default", "ORDER", "b1", "ATTACH"));
        assertEquals(1, single.size());
    }

    private FileObjectEntity buildFile(UUID id, String accessLevel) {
        FileObjectEntity e = new FileObjectEntity();
        e.setId(id);
        e.setTenantId("default");
        e.setBucketName("cudx-files");
        e.setObjectKey("k/" + id);
        e.setOriginalName("a.txt");
        e.setAccessLevel(accessLevel);
        e.setUploadStatus("READY");
        e.setDeleted(false);
        return e;
    }

    private FileBizRelationEntity buildRel(String bizType, String bizId, String bizField, UUID fileId, int sort) {
        FileBizRelationEntity r = new FileBizRelationEntity();
        r.setId(UUID.randomUUID());
        r.setTenantId("default");
        r.setBizType(bizType);
        r.setBizId(bizId);
        r.setBizField(bizField);
        r.setFileId(fileId);
        r.setSortOrder(sort);
        return r;
    }
}
