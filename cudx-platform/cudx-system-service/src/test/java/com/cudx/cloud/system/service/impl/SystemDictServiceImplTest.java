package com.cudx.cloud.system.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.system.dto.DictItemVO;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.enums.EnableStatus;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.i18n.CudxLocaleSupport;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.system.dto.DictItemSaveRequest;
import com.cudx.cloud.system.dto.DictTypeQuery;
import com.cudx.cloud.system.dto.DictTypeSaveRequest;
import com.cudx.cloud.system.dto.DictTypeVO;
import com.cudx.cloud.system.entity.SysDictItemEntity;
import com.cudx.cloud.system.entity.SysDictTypeEntity;
import com.cudx.cloud.system.enums.SystemErrorCode;
import com.cudx.cloud.system.mapper.SysDictItemMapper;
import com.cudx.cloud.system.mapper.SysDictTypeMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.type.ObjectTypeHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.core.env.MapPropertySource;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link SystemDictServiceImpl} 数据字典与 Redis 缓存管理单元测试。
 */
@ExtendWith(MockitoExtension.class)
class SystemDictServiceImplTest {

    @Mock
    private SysDictTypeMapper dictTypeMapper;
    @Mock
    private SysDictItemMapper dictItemMapper;
    @Mock
    private ObjectProvider<StringRedisTemplate> redisProvider;
    @Mock
    private ObjectProvider<StringRedisTemplate> peerProvider;
    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private ValueOperations<String, String> valueOps;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private SystemDictServiceImpl service;

    @BeforeAll
    static void initMybatisLambdaCache() {
        MybatisConfiguration config = new MybatisConfiguration();
        config.getTypeHandlerRegistry().register(UUID.class, ObjectTypeHandler.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), SysDictTypeEntity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), SysDictItemEntity.class);
    }

    @BeforeEach
    void setUp() {
        service = new SystemDictServiceImpl(dictTypeMapper, dictItemMapper, redisProvider, objectMapper);
        UserContextHolder.set(new UserContext(
                "u-1", "admin", "default", Set.of("ADMIN"), Set.of("*"),
                true, UUID.randomUUID().toString(), "ORG1", DataScopeType.ALL, Set.of()));
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
    }

    @Test
    @DisplayName("字典类型分页、新增、编辑（含编码级联改名与内置保护）及级联删除应正确执行")
    void dictTypeCrudAndCascade() {
        SysDictTypeEntity t1 = buildType(UUID.randomUUID(), "order_status", false);
        SysDictItemEntity i1 = buildItem(UUID.randomUUID(), "order_status", "PAID");

        Page<SysDictTypeEntity> mpPage = new Page<>(1, 20);
        mpPage.setRecords(List.of(t1));
        mpPage.setTotal(1L);
        when(dictTypeMapper.selectPage(any(), any())).thenReturn(mpPage);
        when(dictItemMapper.selectList(any())).thenReturn(List.of(i1));

        DictTypeQuery query = new DictTypeQuery();
        query.setKeyword("order");
        query.setStatus("ACTIVE");
        PageResult<DictTypeVO> pageRes = service.pageTypes(query);
        assertEquals(1L, pageRes.total());
        assertEquals(1L, pageRes.records().getFirst().itemCount());

        // 新增与重复校验
        DictTypeSaveRequest saveReq = new DictTypeSaveRequest();
        saveReq.setDictCode("pay_channel");
        saveReq.setDictName("支付渠道");
        saveReq.setStatus("ACTIVE");
        saveReq.setRemark("memo");

        when(dictTypeMapper.selectCount(any())).thenReturn(0L, 1L);
        DictTypeVO created = service.createType(saveReq);
        assertEquals("pay_channel", created.dictCode());
        verify(dictTypeMapper).insert(any(SysDictTypeEntity.class));
        assertThrows(BusinessException.class, () -> service.createType(saveReq));

        // 编辑改码级联更新子项；内置字典禁止改码与删除
        when(dictTypeMapper.selectOne(any())).thenReturn(t1);
        when(dictTypeMapper.selectCount(any())).thenReturn(0L);
        when(dictItemMapper.selectCount(any())).thenReturn(2L);
        DictTypeSaveRequest renameReq = new DictTypeSaveRequest();
        renameReq.setDictCode("order_status_v2");
        renameReq.setDictName("订单状态 v2");
        DictTypeVO renamed = service.updateType(t1.getId(), renameReq);
        assertEquals("order_status_v2", renamed.dictCode());
        verify(dictItemMapper).update(any(SysDictItemEntity.class), any());

        SysDictTypeEntity builtIn = buildType(UUID.randomUUID(), "sys_gender", true);
        when(dictTypeMapper.selectOne(any())).thenReturn(builtIn, builtIn, t1);
        assertThrows(BusinessException.class, () -> service.updateType(builtIn.getId(), renameReq));
        assertThrows(BusinessException.class, () -> service.deleteTypeCascade(builtIn.getId()));

        // 普通字典级联删除
        long removedItems = service.deleteTypeCascade(t1.getId());
        assertEquals(2L, removedItems);
        verify(dictItemMapper).delete(any());
        verify(dictTypeMapper).deleteById(t1.getId());
    }

    @Test
    @DisplayName("字典项列表、新增、默认项互斥、编辑与删除应正常工作")
    void dictItemCrud() {
        assertTrue(service.listItems("", null, null).isEmpty());
        SysDictTypeEntity type = buildType(UUID.randomUUID(), "priority", false);
        SysDictItemEntity item = buildItem(UUID.randomUUID(), "priority", "HIGH");
        when(dictItemMapper.selectList(any())).thenReturn(List.of(item));
        assertEquals(1, service.listItems("priority", "HI", "ACTIVE").size());

        DictItemSaveRequest req = new DictItemSaveRequest();
        req.setItemLabel("高");
        req.setItemValue("HIGH");
        req.setTagType("danger");
        req.setIsDefault(true);
        req.setSortOrder(1);

        when(dictTypeMapper.selectOne(any())).thenReturn(type);
        when(dictItemMapper.selectCount(any())).thenReturn(0L);
        SysDictItemEntity created = service.createItem("priority", req);
        assertEquals("HIGH", created.getItemValue());
        verify(dictItemMapper).update(any(SysDictItemEntity.class), any());
        verify(dictItemMapper).insert(any(SysDictItemEntity.class));

        SysDictItemEntity saved = buildItem(item.getId(), "priority", "URGENT");
        when(dictItemMapper.selectById(item.getId())).thenReturn(item, saved);
        when(dictItemMapper.update(any(SysDictItemEntity.class), any())).thenReturn(1);
        req.setItemValue("URGENT");
        SysDictItemEntity updated = service.updateItem(item.getId(), req);
        assertEquals("URGENT", updated.getItemValue());
        var writes = ArgumentCaptor.forClass(SysDictItemEntity.class);
        verify(dictItemMapper, times(3)).update(writes.capture(), any());
        assertEquals("URGENT", writes.getValue().getItemValue());
        assertEquals(true, writes.getValue().getDefaultItem());

        service.deleteItem(item.getId());
        verify(dictItemMapper).deleteById(item.getId());
    }

    @Test
    @DisplayName("活跃字典项查询、批量查询与全量缓存刷新应支持 Redis 命中、回源写缓存及扫描清理")
    @SuppressWarnings("unchecked")
    void activeItemsCacheAndRefresh() {
        assertTrue(service.listActiveItems("default", "").isEmpty());
        assertTrue(service.batchListActiveItems("default", List.of()).isEmpty());

        when(redisProvider.getIfAvailable()).thenReturn(redisTemplate);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);

        // 缓存未命中 -> 获取已有版本令牌 -> DB 加载 -> 回填带版本令牌的缓存
        SysDictTypeEntity type = buildType(UUID.randomUUID(), "status", false);
        SysDictItemEntity item = buildItem(UUID.randomUUID(), "status", "ACTIVE");
        when(valueOps.get("cudx:dict:ver:default:status")).thenReturn("v-init-1");
        when(valueOps.get(org.mockito.ArgumentMatchers.contains(":status:vv-init-1"))).thenReturn(null);
        when(dictTypeMapper.selectOne(any())).thenReturn(type);
        when(dictItemMapper.selectList(any())).thenReturn(List.of(item));

        Map<String, List<DictItemVO>> batch = service.batchListActiveItems("default", List.of("status", " status ", "status"));
        assertEquals(List.of("status"), List.copyOf(batch.keySet()));
        assertEquals("ACTIVE", batch.get("status").getFirst().value());
        verify(valueOps).get("cudx:dict:ver:default:status");
        var key = ArgumentCaptor.forClass(String.class);
        var json = ArgumentCaptor.forClass(String.class);
        verify(valueOps).set(key.capture(), json.capture(), eq(Duration.ofHours(24)));
        assertTrue(key.getValue().startsWith("cudx:dict:default:"));
        assertTrue(key.getValue().endsWith(":status:vv-init-1"));

        // 回读真实写入的内容，确认命中缓存后不再查库。
        when(valueOps.get(key.getValue())).thenReturn(json.getValue());
        assertEquals(batch.get("status"), service.listActiveItems("default", "status"));
        verify(dictTypeMapper).selectOne(any());
        verify(dictItemMapper).selectList(any());

        // 全量刷新缓存（SCAN 删除 + 重新预热）
        Cursor<String> cursor = mock(Cursor.class);
        when(cursor.hasNext()).thenReturn(true, false);
        when(cursor.next()).thenReturn("cudx:dict:default:status");
        when(redisTemplate.scan(any(ScanOptions.class))).thenReturn(cursor);
        when(dictTypeMapper.selectList(any())).thenReturn(List.of(type));

        int refreshed = service.refreshCache();
        assertEquals(1, refreshed);
        verify(redisTemplate).delete(List.of("cudx:dict:default:status"));
    }

    private SysDictTypeEntity buildType(UUID id, String code, boolean builtIn) {
        SysDictTypeEntity e = new SysDictTypeEntity();
        e.setId(id);
        e.setTenantId("default");
        e.setDictCode(code);
        e.setDictName(code);
        e.setStatus("ACTIVE");
        e.setSystemBuiltIn(builtIn);
        return e;
    }

    private SysDictItemEntity buildItem(UUID id, String code, String value) {
        SysDictItemEntity e = new SysDictItemEntity();
        e.setId(id);
        e.setTenantId("default");
        e.setDictCode(code);
        e.setItemLabel(value);
        e.setItemValue(value);
        e.setStatus("ACTIVE");
        e.setSortOrder(1);
        return e;
    }

    /** 字典版本更新失败时直查数据库，补偿成功后恢复缓存且停止重试。 */
    @Test
    void retryVersionRefreshRestoresCacheOnlyAfterSuccess() {
        String versionKey = "cudx:dict:ver:default:status";
        var removed = buildItem(UUID.randomUUID(), "status", "REMOVED");
        when(dictItemMapper.selectById(removed.getId())).thenReturn(removed);
        when(dictTypeMapper.selectOne(any())).thenReturn(buildType(UUID.randomUUID(), "status", false));
        when(dictItemMapper.selectList(any())).thenReturn(List.of());
        when(redisProvider.getIfAvailable()).thenReturn(redisTemplate);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        doThrow(new IllegalStateException("更新失败"))
                .doThrow(new IllegalStateException("首次重试失败"))
                .doNothing().when(valueOps).set(eq(versionKey), anyString(), eq(Duration.ofHours(24)));

        service.deleteItem(removed.getId());
        verify(redisTemplate).delete(versionKey);
        service.retryPendingVersionRefreshes();
        assertTrue(service.listActiveItems("default", "status").isEmpty());
        verify(valueOps, never()).get(anyString());
        verify(dictItemMapper).selectList(any());

        service.retryPendingVersionRefreshes();
        service.retryPendingVersionRefreshes();
        var versions = ArgumentCaptor.forClass(String.class);
        verify(valueOps, times(3)).set(eq(versionKey), versions.capture(), eq(Duration.ofHours(24)));
        String current = versions.getValue();
        when(valueOps.get(versionKey)).thenReturn(current);
        when(valueOps.get(org.mockito.ArgumentMatchers.endsWith(":status:v" + current))).thenReturn("[]");
        assertTrue(service.listActiveItems("default", "status").isEmpty());
        verify(valueOps).get(versionKey);
        verify(dictItemMapper).selectList(any());
    }

    /** 两个独立服务实例通过共享存储感知删除与全量刷新，所有版本键均须限时保留。 */
    @Test
    @EnabledIfSystemProperty(named = "cudx.redis.test.port", matches = "[1-9][0-9]{0,4}")
    void sharedVersionsExpireAndInvalidatePeer() {
        String tenant = UUID.randomUUID().toString();
        UserContextHolder.set(new UserContext("u-1", "admin", tenant, Set.of("ADMIN"), Set.of("*"),
                true, UUID.randomUUID().toString(), "ORG1", DataScopeType.ALL, Set.of()));
        int port = Integer.parseInt(System.getProperty("cudx.redis.test.port"));
        var first = new LettuceConnectionFactory("127.0.0.1", port);
        var second = new LettuceConnectionFactory("127.0.0.1", port);
        first.afterPropertiesSet();
        second.afterPropertiesSet();
        var store = new StringRedisTemplate(first);
        String key = "cudx:dict:ver:" + tenant + ":status";
        try {
            when(redisProvider.getIfAvailable()).thenReturn(store);
            var peerStore = new StringRedisTemplate(second);
            when(peerProvider.getIfAvailable()).thenReturn(peerStore);
            var peer = new SystemDictServiceImpl(dictTypeMapper, dictItemMapper, peerProvider, objectMapper);
            var type = buildType(UUID.randomUUID(), "status", false);
            var old = buildItem(UUID.randomUUID(), "status", "old");
            type.setTenantId(tenant);
            old.setTenantId(tenant);
            when(dictTypeMapper.selectOne(any())).thenReturn(type);
            var updated = buildItem(UUID.randomUUID(), "status", "updated");
            updated.setTenantId(tenant);
            when(dictItemMapper.selectList(any())).thenReturn(List.of(old)).thenReturn(List.of()).thenReturn(List.of(updated));
            when(dictItemMapper.selectById(old.getId())).thenReturn(old);
            when(dictTypeMapper.selectList(any())).thenReturn(List.of(type));

            assertEquals("old", peer.listActiveItems(tenant, "status").getFirst().value());
            String initial = store.opsForValue().get(key);
            assertTrue(store.getExpire(key) > 0, "初始化版本必须设置有效期");
            assertEquals("old", service.listActiveItems(tenant, "status").getFirst().value());
            verify(dictItemMapper).selectList(any());

            service.deleteItem(old.getId());
            String changed = store.opsForValue().get(key);
            assertNotEquals(initial, changed);
            assertTrue(store.getExpire(key) > 0, "删除后轮换的版本必须设置有效期");
            assertTrue(peer.listActiveItems(tenant, "status").isEmpty());
            assertEquals(1, service.refreshCache());
            assertNotEquals(changed, store.opsForValue().get(key));
            assertTrue(store.getExpire(key) > 0, "全量刷新后的版本必须设置有效期");
            assertEquals("updated", peer.listActiveItems(tenant, "status").getFirst().value());
            verify(dictItemMapper, times(3)).selectList(any());
        } finally {
            store.delete(key);
            try (var cursor = store.scan(ScanOptions.scanOptions().match("cudx:dict:" + tenant + ":*").build())) {
                cursor.forEachRemaining(store::delete);
            }
            first.destroy();
            second.destroy();
        }
    }

    /** 字典失效失败后由生产调度配置触发重试，测试不直接调用补偿方法。 */
    @Test
    void schedulesFailedVersionRefresh() {
        String key = "cudx:dict:ver:default:status";
        var item = buildItem(UUID.randomUUID(), "status", "old");
        when(dictItemMapper.selectById(item.getId())).thenReturn(item);
        when(redisProvider.getIfAvailable()).thenReturn(redisTemplate);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        doThrow(new IllegalStateException("轮换失败")).doNothing()
                .when(valueOps).set(eq(key), anyString(), eq(Duration.ofHours(24)));

        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource(
                    "test", Map.of("cudx.system.dict-cache-retry-ms", "50")));
            context.scan("com.cudx.cloud.system.config");
            context.registerBean(SystemDictServiceImpl.class, () -> service);
            context.refresh();
            service.deleteItem(item.getId());
            verify(valueOps, timeout(3000).times(2)).set(eq(key), anyString(), eq(Duration.ofHours(24)));
        }
    }

    /** 只统计真正写入的字典，版本切换失败时本机直查并等待补偿。 */
    @Test
    @SuppressWarnings("unchecked")
    void refreshCountsOnlyPublishedItemsAndRetriesFailedVersions() {
        when(redisProvider.getIfAvailable()).thenReturn(redisTemplate);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(redisTemplate.scan(any(ScanOptions.class))).thenReturn(mock(Cursor.class));
        var type = buildType(UUID.randomUUID(), "status", false);
        when(dictTypeMapper.selectList(any())).thenReturn(List.of(type));
        when(dictTypeMapper.selectOne(any())).thenReturn(type);
        when(dictItemMapper.selectList(any())).thenReturn(List.of(buildItem(UUID.randomUUID(), "status", "updated")));
        String key = "cudx:dict:ver:default:status";
        doThrow(new IllegalStateException("版本写入失败")).doNothing()
                .when(valueOps).set(eq(key), anyString(), any(Duration.class));
        assertEquals(0, service.refreshCache());
        assertEquals("updated", service.listActiveItems("default", "status").getFirst().value());
        verify(valueOps, never()).get(anyString());
        service.retryPendingVersionRefreshes();
        verify(valueOps, times(2)).set(eq(key), anyString(), eq(Duration.ofHours(24)));

        doThrow(new IllegalStateException("缓存写入失败")).doNothing().when(valueOps)
                .set(org.mockito.ArgumentMatchers.startsWith("cudx:dict:default:"), anyString(), any(Duration.class));
        assertEquals(0, service.refreshCache());
        assertEquals(1, service.refreshCache());
    }

    /** 未配置缓存时没有可预热的目标。 */
    @Test
    void refreshWithoutStorageDoesNotLoadItems() {
        assertEquals(0, service.refreshCache());
        verify(dictTypeMapper, never()).selectList(any());
    }

    /** 旧补偿写入完成但尚未返回时发生第二次失败，下一轮仍需补偿新变更。 */
    @Test
    void completingRetryKeepsNewerFailure() {
        var first = buildItem(UUID.randomUUID(), "status", "first");
        var second = buildItem(UUID.randomUUID(), "status", "second");
        when(dictItemMapper.selectById(first.getId())).thenReturn(first);
        when(dictItemMapper.selectById(second.getId())).thenReturn(second);
        when(redisProvider.getIfAvailable()).thenReturn(redisTemplate);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        String key = "cudx:dict:ver:default:status";
        doThrow(new IllegalStateException("首次变更失败"))
                .doAnswer(call -> {
                    service.deleteItem(second.getId());
                    return null;
                })
                .doThrow(new IllegalStateException("第二次变更失败"))
                .doNothing().when(valueOps).set(eq(key), anyString(), any(Duration.class));

        service.deleteItem(first.getId());
        service.retryPendingVersionRefreshes();
        verify(valueOps, times(3)).set(eq(key), anyString(), any(Duration.class));
        service.retryPendingVersionRefreshes();
        service.retryPendingVersionRefreshes();
        verify(valueOps, times(4)).set(eq(key), anyString(), any(Duration.class));
    }

    /** 空白编码不得触发查重、写入或缓存操作。 */
    @Test
    void blankCodeIsRejectedBeforePersistence() {
        var request = new DictTypeSaveRequest();
        request.setDictName("优先级");
        request.setDictCode("   ");
        var error = assertThrows(BusinessException.class, () -> service.createType(request));
        assertEquals(SystemErrorCode.DICT_CODE_REQUIRED.messageCode(), error.getMessageCode());
        verifyNoInteractions(dictTypeMapper, dictItemMapper, redisProvider);
    }

    /** 状态非法时不得插入字典或刷新缓存。 */
    @Test
    void invalidTypeStatusRejectsInsert() {
        var request = new DictTypeSaveRequest();
        request.setDictCode("priority");
        request.setDictName("优先级");
        request.setStatus("unknown");
        var error = assertThrows(BusinessException.class, () -> service.createType(request));
        assertEquals(SystemErrorCode.DICT_STATUS_INVALID.messageCode(), error.getMessageCode());
        verify(dictTypeMapper, never()).insert(any(SysDictTypeEntity.class));
        verifyNoInteractions(dictItemMapper, redisProvider);
    }

    /** 空白状态使用启用默认值，备注去除首尾空格。 */
    @Test
    void blankTypeStatusDefaultsToActive() {
        var request = new DictTypeSaveRequest();
        request.setDictCode("priority");
        request.setDictName("优先级");
        request.setStatus(" ");
        request.setRemark("  工单  ");
        var saved = service.createType(request);
        assertEquals("ACTIVE", saved.status());
        assertEquals("工单", saved.remark());
        verify(dictTypeMapper).insert(any(SysDictTypeEntity.class));
    }

    /** 父类型不存在时禁止创建孤立字典项。 */
    @Test
    void missingTypeRejectsItemCreation() {
        var error = assertThrows(BusinessException.class, () -> service.createItem("missing", defaultItemRequest()));
        assertEquals(SystemErrorCode.DICT_TYPE_NOT_FOUND_BY_CODE.messageCode(), error.getMessageCode());
        verifyNoInteractions(dictItemMapper, redisProvider);
    }

    /** 类型不存在时不能触发级联删除。 */
    @Test
    void missingTypeRejectsCascade() {
        UUID id = UUID.randomUUID();
        var error = assertThrows(BusinessException.class, () -> service.deleteTypeCascade(id));
        assertEquals(SystemErrorCode.DICT_TYPE_NOT_FOUND.messageCode(), error.getMessageCode());
        verify(dictTypeMapper, never()).deleteById(id);
        verifyNoInteractions(dictItemMapper, redisProvider);
    }

    /** 缺失的目标和其他租户的目标都不允许编辑或删除。 */
    @Test
    void missingAndForeignItemsAreIndistinguishable() {
        var foreign = buildItem(UUID.randomUUID(), "priority", "high");
        foreign.setTenantId("other");
        UUID missing = UUID.randomUUID();
        when(dictItemMapper.selectById(missing)).thenReturn(null);
        when(dictItemMapper.selectById(foreign.getId())).thenReturn(foreign);
        for (UUID id : List.of(missing, foreign.getId())) {
            var edit = assertThrows(BusinessException.class, () -> service.updateItem(id, defaultItemRequest()));
            var removal = assertThrows(BusinessException.class, () -> service.deleteItem(id));
            assertEquals(SystemErrorCode.DICT_ITEM_NOT_FOUND.messageCode(), edit.getMessageCode());
            assertEquals(SystemErrorCode.DICT_ITEM_NOT_FOUND.messageCode(), removal.getMessageCode());
            verify(dictItemMapper, never()).deleteById(id);
        }
        verify(dictItemMapper, never()).update(any(SysDictItemEntity.class), any());
        verifyNoInteractions(dictTypeMapper, redisProvider);
    }

    /** 重复键值的新增和修改都不能清除原来的默认标记。 */
    @Test
    void duplicateValuePreservesExistingDefault() {
        var item = buildItem(UUID.randomUUID(), "priority", "normal");
        when(dictItemMapper.selectById(item.getId())).thenReturn(item);
        when(dictTypeMapper.selectOne(any())).thenReturn(buildType(UUID.randomUUID(), "priority", false));
        when(dictItemMapper.selectCount(any())).thenReturn(1L);

        var create = assertThrows(BusinessException.class, () -> service.createItem("priority", defaultItemRequest()));
        var edit = assertThrows(BusinessException.class, () -> service.updateItem(item.getId(), defaultItemRequest()));
        assertEquals(SystemErrorCode.DICT_ITEM_VALUE_EXISTS.messageCode(), create.getMessageCode());
        assertEquals(SystemErrorCode.DICT_ITEM_VALUE_EXISTS.messageCode(), edit.getMessageCode());
        verify(dictItemMapper, never()).insert(any(SysDictItemEntity.class));
        verify(dictItemMapper, never()).update(any(SysDictItemEntity.class), any());
        verifyNoInteractions(redisProvider);
    }

    /**
     * 构造设置默认项的有效请求。
     *
     * @return 高优先级字典项
     */
    private DictItemSaveRequest defaultItemRequest() {
        var request = new DictItemSaveRequest();
        request.setItemValue("high");
        request.setItemLabel("高");
        request.setIsDefault(true);
        return request;
    }

    /** 空请求和只含空白编码的批次不应访问存储。 */
    @Test
    void emptyBatchesSkipStorage() {
        assertTrue(service.batchListActiveItems(null, null).isEmpty());
        assertTrue(service.batchListActiveItems(null, List.of()).isEmpty());
        assertTrue(service.batchListActiveItems(null, List.of(" ", "")).isEmpty());
        verifyNoInteractions(dictTypeMapper, dictItemMapper, redisProvider);
    }

    /** 未配置缓存时，不存在的字典返回空列表且不查子项。 */
    @Test
    void missingDictionarySkipsItemLookup() {
        assertEquals(List.of(), service.listActiveItems(null, "missing"));
        verify(dictTypeMapper).selectOne(any());
        verifyNoInteractions(dictItemMapper);
    }

    /** 停用的字典类型不能暴露子项。 */
    @Test
    void disabledDictionarySkipsItemLookup() {
        var type = buildType(UUID.randomUUID(), "priority", false);
        type.setStatus(EnableStatus.DISABLED.name());
        when(dictTypeMapper.selectOne(any())).thenReturn(type);
        assertEquals(List.of(), service.listActiveItems(null, "priority"));
        verifyNoInteractions(dictItemMapper);
    }

    /** 无缓存时按当前语言选择有效翻译，忽略空白和空值并补齐展示字段。 */
    @Test
    void uncachedItemsUseValidTranslationsAndPresentationDefaults() {
        var previous = LocaleContextHolder.getLocaleContext();
        try {
            LocaleContextHolder.setLocale(Locale.US);
            var item = buildItem(UUID.randomUUID(), "priority", "high");
            item.setItemLabel("高");
            item.setSortOrder(null);
            item.setI18nLabels("""
                    {" en-US ":" High ","fr":"  ","de":null}
                    """);
            stubPriority(item);
            assertEquals(List.of(new DictItemVO("priority", "High", "high", "", "", false, 0)),
                    service.listActiveItems(null, "priority"));
            LocaleContextHolder.setLocale(Locale.FRANCE);
            assertEquals("高", service.listActiveItems(null, "priority").getFirst().label());
        } finally {
            LocaleContextHolder.setLocaleContext(previous);
        }
    }

    /** 版本读取异常时直接回源，恢复后重新使用当前租户已有的缓存。 */
    @Test
    void versionReadFailureBypassesCacheUntilRecovery() {
        stubCache();
        stubPriority(buildItem(UUID.randomUUID(), "priority", "fresh"));
        String versionKey = "cudx:dict:ver:default:priority";
        when(valueOps.get(versionKey)).thenThrow(new IllegalStateException("版本读取失败")).thenReturn("42");
        when(valueOps.get(priorityKey("42"))).thenReturn("[]");

        assertEquals("fresh", service.listActiveItems(" ", "priority").getFirst().value());
        verify(valueOps, never()).set(anyString(), anyString(), any(Duration.class));
        assertTrue(service.listActiveItems(null, "priority").isEmpty());
        verify(dictItemMapper, times(1)).selectList(any());
    }

    /** 版本初始化竞争失败时使用其他实例已写入的版本，不回源覆盖。 */
    @Test
    void versionInitializationUsesWinningCacheEntry() {
        stubCache();
        String versionKey = "cudx:dict:ver:default:priority";
        when(valueOps.get(versionKey)).thenReturn(null, "winner");
        when(valueOps.setIfAbsent(eq(versionKey), anyString(), eq(Duration.ofHours(24)))).thenReturn(false);
        when(valueOps.get(priorityKey("winner"))).thenReturn("""
                [{"dictCode":"priority","label":"高","value":"high","tagType":"","cssClass":"","isDefault":true,"sortOrder":1}]
                """);
        assertEquals(List.of(new DictItemVO("priority", "高", "high", "", "", true, 1)),
                service.listActiveItems(null, "priority"));
        verifyNoInteractions(dictTypeMapper, dictItemMapper);
        verify(valueOps, never()).set(anyString(), anyString(), any(Duration.class));
    }

    /** 缓存内容损坏时返回数据库结果，并修复同一版本下的缓存。 */
    @Test
    void malformedCacheEntryIsReplacedWithDatabaseResult() {
        stubCache();
        stubPriority(buildItem(UUID.randomUUID(), "priority", "fresh"));
        when(valueOps.get("cudx:dict:ver:default:priority")).thenReturn("42");
        String key = priorityKey("42");
        when(valueOps.get(key)).thenReturn("{");

        var expected = List.of(new DictItemVO("priority", "fresh", "fresh", "", "", false, 1));
        assertEquals(expected, service.listActiveItems(null, "priority"));
        var json = ArgumentCaptor.forClass(String.class);
        verify(valueOps).set(eq(key), json.capture(), eq(Duration.ofHours(24)));
        assertEquals(objectMapper.valueToTree(expected), objectMapper.readTree(json.getValue()));
    }

    /** 配置可用的字符串缓存。 */
    private void stubCache() {
        when(redisProvider.getIfAvailable()).thenReturn(redisTemplate);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
    }

    /**
     * 设置唯一可用的优先级选项。
     *
     * @param item 数据库返回的选项
     */
    private void stubPriority(SysDictItemEntity item) {
        when(dictTypeMapper.selectOne(any())).thenReturn(buildType(UUID.randomUUID(), "priority", false));
        when(dictItemMapper.selectList(any())).thenReturn(List.of(item));
    }

    /**
     * 获取默认租户当前语种下的优先级缓存键。
     *
     * @param version 版本令牌
     * @return 字典内容键
     */
    private String priorityKey(String version) {
        return "cudx:dict:default:" + CudxLocaleSupport.currentLanguageTag() + ":priority:v" + version;
    }
}
