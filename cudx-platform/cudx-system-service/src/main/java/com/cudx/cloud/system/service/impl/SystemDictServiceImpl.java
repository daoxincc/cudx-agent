package com.cudx.cloud.system.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.api.audit.annotation.DataChangeAudit;
import com.cudx.cloud.api.system.dto.DictItemVO;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.enums.EnableStatus;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.system.enums.SystemErrorCode;
import com.cudx.cloud.common.i18n.CudxLocaleSupport;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.JsonSupport;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.system.dto.DictItemSaveRequest;
import com.cudx.cloud.system.dto.DictTypeQuery;
import com.cudx.cloud.system.dto.DictTypeSaveRequest;
import com.cudx.cloud.system.dto.DictTypeVO;
import com.cudx.cloud.system.entity.SysDictItemEntity;
import com.cudx.cloud.system.entity.SysDictTypeEntity;
import com.cudx.cloud.system.mapper.SysDictItemMapper;
import com.cudx.cloud.system.mapper.SysDictTypeMapper;
import com.cudx.cloud.system.service.SystemDictService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 系统数据字典管理与 Redis 缓存业务实现。
 */
@Service
public class SystemDictServiceImpl implements SystemDictService {

    private static final Logger log = LoggerFactory.getLogger(SystemDictServiceImpl.class);
    private static final String CACHE_KEY_PREFIX = "cudx:dict:";
    private static final String VERSION_KEY_PREFIX = "cudx:dict:ver:";
    private static final Duration CACHE_TTL = Duration.ofHours(24);
    private static final long BYPASS_WINDOW_MS = 60_000L;
    private static final TypeReference<List<DictItemVO>> ITEM_LIST_TYPE = new TypeReference<>() {};

    private final SysDictTypeMapper dictTypeMapper;
    private final SysDictItemMapper dictItemMapper;
    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;
    private final ObjectMapper objectMapper;
    /** 失效失败后的本机短时直查熔断表（tenantId:dictCode -> 截止毫秒时间戳） */
    private final Map<String, Long> localBypassUntilMs = new ConcurrentHashMap<>();
    /** 失效失败待后台补偿刷新全新 UUID 版本令牌的字典集合（tenantId:dictCode） */
    private final Set<String> pendingVersionRefresh = ConcurrentHashMap.newKeySet();

    /**
     * 构造数据字典业务实现。
     *
     * @param dictTypeMapper        字典类型 Mapper
     * @param dictItemMapper        字典项 Mapper
     * @param redisTemplateProvider Redis 模板提供者
     * @param objectMapper          JSON 序列化器
     */
    public SystemDictServiceImpl(
            SysDictTypeMapper dictTypeMapper,
            SysDictItemMapper dictItemMapper,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            ObjectMapper objectMapper
    ) {
        this.dictTypeMapper = dictTypeMapper;
        this.dictItemMapper = dictItemMapper;
        this.redisTemplateProvider = redisTemplateProvider;
        this.objectMapper = objectMapper;
    }

    @Override
    public PageResult<DictTypeVO> pageTypes(DictTypeQuery query) {
        DictTypeQuery q = query != null ? query : new DictTypeQuery();
        long current = Math.max(1L, q.getPageNum());
        long size = Math.min(100L, Math.max(1L, q.getPageSize()));
        String tenantId = currentTenant();

        LambdaQueryWrapper<SysDictTypeEntity> wrapper = new LambdaQueryWrapper<SysDictTypeEntity>()
                .eq(SysDictTypeEntity::getTenantId, tenantId)
                .eq(StringUtils.hasText(q.getStatus()), SysDictTypeEntity::getStatus, normalizeStatusNullable(q.getStatus()))
                .and(StringUtils.hasText(q.getKeyword()), w -> w
                        .like(SysDictTypeEntity::getDictName, q.getKeyword().trim())
                        .or().like(SysDictTypeEntity::getDictCode, q.getKeyword().trim()))
                .orderByDesc(SysDictTypeEntity::getSystemBuiltIn)
                .orderByAsc(SysDictTypeEntity::getDictCode);

        Page<SysDictTypeEntity> page = dictTypeMapper.selectPage(new Page<>(current, size), wrapper);
        List<SysDictTypeEntity> records = page.getRecords();
        if (records.isEmpty()) {
            return PageResult.of(List.of(), page.getTotal(), current, size);
        }

        List<String> codes = records.stream().map(SysDictTypeEntity::getDictCode).toList();
        Map<String, Long> countMap = dictItemMapper.selectList(
                        new LambdaQueryWrapper<SysDictItemEntity>()
                                .select(SysDictItemEntity::getDictCode)
                                .eq(SysDictItemEntity::getTenantId, tenantId)
                                .in(SysDictItemEntity::getDictCode, codes))
                .stream()
                .collect(Collectors.groupingBy(SysDictItemEntity::getDictCode, Collectors.counting()));

        List<DictTypeVO> voList = records.stream()
                .map(entity -> toTypeVO(entity, countMap.getOrDefault(entity.getDictCode(), 0L)))
                .toList();
        return PageResult.of(voList, page.getTotal(), current, size);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("新增字典类型")
    public DictTypeVO createType(DictTypeSaveRequest request) {
        String tenantId = currentTenant();
        String code = normalizeCode(request.getDictCode());
        String name = request.getDictName().trim();

        long exists = dictTypeMapper.selectCount(new LambdaQueryWrapper<SysDictTypeEntity>()
                .eq(SysDictTypeEntity::getTenantId, tenantId)
                .eq(SysDictTypeEntity::getDictCode, code));
        if (exists > 0) {
            // 字典编码已存在：{0}
            throw BusinessException.of(SystemErrorCode.DICT_CODE_EXISTS, code);
        }

        OffsetDateTime now = OffsetDateTime.now();
        String operator = currentUsername();
        SysDictTypeEntity entity = new SysDictTypeEntity();
        entity.setId(UuidV7Util.nextId());
        entity.setTenantId(tenantId);
        entity.setDictCode(code);
        entity.setDictName(name);
        entity.setStatus(normalizeStatus(request.getStatus()));
        entity.setSystemBuiltIn(false);
        entity.setRemark(request.getRemark() != null ? request.getRemark().trim() : "");
        entity.setCreatedBy(operator);
        entity.setUpdatedBy(operator);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        entity.setDeleted(false);

        dictTypeMapper.insert(entity);
        evictCache(tenantId, code);
        return toTypeVO(entity, 0L);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("编辑字典类型")
    public DictTypeVO updateType(UUID id, DictTypeSaveRequest request) {
        String tenantId = currentTenant();
        SysDictTypeEntity existing = requireType(tenantId, id);
        String oldCode = existing.getDictCode();
        String newCode = normalizeCode(request.getDictCode());

        if (!Objects.equals(oldCode, newCode)) {
            if (Boolean.TRUE.equals(existing.getSystemBuiltIn())) {
                // 系统内置字典禁止修改字典编码
                throw BusinessException.of(SystemErrorCode.DICT_BUILTIN_RENAME_FORBIDDEN);
            }
            long duplicate = dictTypeMapper.selectCount(new LambdaQueryWrapper<SysDictTypeEntity>()
                    .eq(SysDictTypeEntity::getTenantId, tenantId)
                    .eq(SysDictTypeEntity::getDictCode, newCode)
                    .ne(SysDictTypeEntity::getId, id));
            if (duplicate > 0) {
                // 字典编码已存在：{0}
                throw BusinessException.of(SystemErrorCode.DICT_CODE_EXISTS, newCode);
            }
            // 级联更新子字典项的 dict_code
            dictItemMapper.update(new LambdaUpdateWrapper<SysDictItemEntity>()
                    .eq(SysDictItemEntity::getTenantId, tenantId)
                    .eq(SysDictItemEntity::getDictCode, oldCode)
                    .set(SysDictItemEntity::getDictCode, newCode)
                    .set(SysDictItemEntity::getUpdatedBy, currentUsername())
                    .set(SysDictItemEntity::getUpdatedAt, OffsetDateTime.now()));
        }

        existing.setDictCode(newCode);
        existing.setDictName(request.getDictName().trim());
        existing.setStatus(normalizeStatus(request.getStatus()));
        existing.setRemark(request.getRemark() != null ? request.getRemark().trim() : "");
        existing.setUpdatedBy(currentUsername());
        existing.setUpdatedAt(OffsetDateTime.now());
        dictTypeMapper.updateById(existing);

        evictCache(tenantId, oldCode);
        if (!Objects.equals(oldCode, newCode)) {
            evictCache(tenantId, newCode);
        }
        long itemCount = countItems(tenantId, newCode);
        return toTypeVO(existing, itemCount);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("级联删除字典类型")
    public long deleteTypeCascade(UUID id) {
        String tenantId = currentTenant();
        SysDictTypeEntity existing = requireType(tenantId, id);
        if (Boolean.TRUE.equals(existing.getSystemBuiltIn())) {
            // 系统内置字典禁止删除：{0}
            throw BusinessException.of(SystemErrorCode.DICT_BUILTIN_DELETE_FORBIDDEN, existing.getDictCode());
        }
        String code = existing.getDictCode();
        long itemCount = countItems(tenantId, code);
        if (itemCount > 0) {
            dictItemMapper.delete(new LambdaQueryWrapper<SysDictItemEntity>()
                    .eq(SysDictItemEntity::getTenantId, tenantId)
                    .eq(SysDictItemEntity::getDictCode, code));
        }
        dictTypeMapper.deleteById(id);
        evictCache(tenantId, code);
        return itemCount;
    }

    @Override
    public List<SysDictItemEntity> listItems(String dictCode, String keyword, String status) {
        if (!StringUtils.hasText(dictCode)) {
            return List.of();
        }
        String tenantId = currentTenant();
        String code = dictCode.trim();
        return dictItemMapper.selectList(new LambdaQueryWrapper<SysDictItemEntity>()
                .eq(SysDictItemEntity::getTenantId, tenantId)
                .eq(SysDictItemEntity::getDictCode, code)
                .eq(StringUtils.hasText(status), SysDictItemEntity::getStatus, normalizeStatusNullable(status))
                .and(StringUtils.hasText(keyword), w -> w
                        .like(SysDictItemEntity::getItemLabel, keyword.trim())
                        .or().like(SysDictItemEntity::getItemValue, keyword.trim()))
                .orderByAsc(SysDictItemEntity::getSortOrder)
                .orderByAsc(SysDictItemEntity::getCreatedAt));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("新增字典项")
    public SysDictItemEntity createItem(String dictCode, DictItemSaveRequest request) {
        String tenantId = currentTenant();
        String code = normalizeCode(dictCode);
        requireTypeByCode(tenantId, code);

        String itemValue = request.getItemValue().trim();
        long duplicate = dictItemMapper.selectCount(new LambdaQueryWrapper<SysDictItemEntity>()
                .eq(SysDictItemEntity::getTenantId, tenantId)
                .eq(SysDictItemEntity::getDictCode, code)
                .eq(SysDictItemEntity::getItemValue, itemValue));
        if (duplicate > 0) {
            // 当前字典下已存在相同键值：{0}
            throw BusinessException.of(SystemErrorCode.DICT_ITEM_VALUE_EXISTS, itemValue);
        }

        boolean isDefault = Boolean.TRUE.equals(request.getIsDefault());
        if (isDefault) {
            clearDefaultFlag(tenantId, code, null);
        }

        OffsetDateTime now = OffsetDateTime.now();
        String operator = currentUsername();
        SysDictItemEntity entity = new SysDictItemEntity();
        entity.setId(UuidV7Util.nextId());
        entity.setTenantId(tenantId);
        entity.setDictCode(code);
        entity.setItemLabel(request.getItemLabel().trim());
        entity.setI18nLabels(JsonSupport.toJson(objectMapper,
                CudxLocaleSupport.sanitizeLabels(request.getI18nLabels()), "{}"));
        entity.setItemValue(itemValue);
        entity.setTagType(request.getTagType() != null ? request.getTagType().trim() : "");
        entity.setCssClass(request.getCssClass() != null ? request.getCssClass().trim() : "");
        entity.setDefaultItem(isDefault);
        entity.setSortOrder(request.getSortOrder() != null ? request.getSortOrder() : 0);
        entity.setStatus(normalizeStatus(request.getStatus()));
        entity.setRemark(request.getRemark() != null ? request.getRemark().trim() : "");
        entity.setCreatedBy(operator);
        entity.setUpdatedBy(operator);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        entity.setDeleted(false);

        dictItemMapper.insert(entity);
        evictCache(tenantId, code);
        return entity;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("编辑字典项")
    public SysDictItemEntity updateItem(UUID id, DictItemSaveRequest request) {
        String tenantId = currentTenant();
        SysDictItemEntity existing = dictItemMapper.selectById(id);
        if (existing == null || !Objects.equals(tenantId, existing.getTenantId())) {
            // 字典项不存在
            throw BusinessException.of(SystemErrorCode.DICT_ITEM_NOT_FOUND);
        }
        String code = existing.getDictCode();
        String newValue = request.getItemValue().trim();
        if (!Objects.equals(existing.getItemValue(), newValue)) {
            long duplicate = dictItemMapper.selectCount(new LambdaQueryWrapper<SysDictItemEntity>()
                    .eq(SysDictItemEntity::getTenantId, tenantId)
                    .eq(SysDictItemEntity::getDictCode, code)
                    .eq(SysDictItemEntity::getItemValue, newValue)
                    .ne(SysDictItemEntity::getId, id));
            if (duplicate > 0) {
                // 当前字典下已存在相同键值：{0}
                throw BusinessException.of(SystemErrorCode.DICT_ITEM_VALUE_EXISTS, newValue);
            }
        }

        boolean isDefault = Boolean.TRUE.equals(request.getIsDefault());
        if (isDefault) {
            clearDefaultFlag(tenantId, code, id);
        }

        existing.setItemLabel(request.getItemLabel().trim());
        if (request.getI18nLabels() != null) {
            existing.setI18nLabels(JsonSupport.toJson(objectMapper,
                    CudxLocaleSupport.sanitizeLabels(request.getI18nLabels()), "{}"));
        }
        existing.setItemValue(newValue);
        existing.setTagType(request.getTagType() != null ? request.getTagType().trim() : "");
        existing.setCssClass(request.getCssClass() != null ? request.getCssClass().trim() : "");
        existing.setDefaultItem(isDefault);
        existing.setSortOrder(request.getSortOrder() != null ? request.getSortOrder() : 0);
        existing.setStatus(normalizeStatus(request.getStatus()));
        existing.setRemark(request.getRemark() != null ? request.getRemark().trim() : "");
        existing.setUpdatedBy(currentUsername());
        existing.setUpdatedAt(OffsetDateTime.now());

        dictItemMapper.updateById(existing);
        evictCache(tenantId, code);
        return existing;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataChangeAudit("删除字典项")
    public void deleteItem(UUID id) {
        String tenantId = currentTenant();
        SysDictItemEntity existing = dictItemMapper.selectById(id);
        if (existing == null || !Objects.equals(tenantId, existing.getTenantId())) {
            // 字典项不存在
            throw BusinessException.of(SystemErrorCode.DICT_ITEM_NOT_FOUND);
        }
        dictItemMapper.deleteById(id);
        evictCache(tenantId, existing.getDictCode());
    }

    @Override
    public List<DictItemVO> listActiveItems(String tenantId, String dictCode) {
        if (!StringUtils.hasText(dictCode)) {
            return List.of();
        }
        String resolvedTenant = StringUtils.hasText(tenantId) ? tenantId.trim() : currentTenant();
        String code = dictCode.trim();
        String localeTag = CudxLocaleSupport.currentLanguageTag();
        if (isLocalBypassActive(resolvedTenant, code)) {
            return loadActiveItemsFromDb(resolvedTenant, code, localeTag);
        }
        String versionToken = resolveOrInitVersionToken(resolvedTenant, code);
        if (versionToken == null) {
            return loadActiveItemsFromDb(resolvedTenant, code, localeTag);
        }
        List<DictItemVO> cached = readCache(resolvedTenant, localeTag, code, versionToken);
        if (cached != null) {
            return cached;
        }
        List<DictItemVO> loaded = loadActiveItemsFromDb(resolvedTenant, code, localeTag);
        // 写回缓存时绑定本次读之前获取的 versionToken；若期间写事务已切换至新 UUID 版本令牌，慢读回填绝不会污染新版缓存
        writeCache(resolvedTenant, localeTag, code, versionToken, loaded);
        return loaded;
    }

    @Override
    public Map<String, List<DictItemVO>> batchListActiveItems(String tenantId, List<String> dictCodes) {
        if (dictCodes == null || dictCodes.isEmpty()) {
            return Collections.emptyMap();
        }
        String resolvedTenant = StringUtils.hasText(tenantId) ? tenantId.trim() : currentTenant();
        Map<String, List<DictItemVO>> result = new LinkedHashMap<>();
        for (String rawCode : dictCodes) {
            if (StringUtils.hasText(rawCode)) {
                String code = rawCode.trim();
                result.putIfAbsent(code, listActiveItems(resolvedTenant, code));
            }
        }
        return result;
    }

    @Override
    public int refreshCache() {
        String tenantId = currentTenant();
        StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
        if (redis != null) {
            ScanOptions scanOptions = ScanOptions.scanOptions()
                    .match(CACHE_KEY_PREFIX + tenantId + ":*")
                    .count(200)
                    .build();
            try (Cursor<String> cursor = redis.scan(scanOptions)) {
                List<String> batch = new ArrayList<>(200);
                while (cursor.hasNext()) {
                    batch.add(cursor.next());
                    if (batch.size() >= 200) {
                        redis.delete(batch);
                        batch.clear();
                    }
                }
                if (!batch.isEmpty()) {
                    redis.delete(batch);
                }
            } catch (Exception ex) {
                log.warn("Failed to clear dict cache keys for tenant={}: {}", tenantId, ex.getMessage());
            }
        }
        List<SysDictTypeEntity> activeTypes = dictTypeMapper.selectList(
                new LambdaQueryWrapper<SysDictTypeEntity>()
                        .eq(SysDictTypeEntity::getTenantId, tenantId)
                        .eq(SysDictTypeEntity::getStatus, EnableStatus.ACTIVE.name()));
        String localeTag = CudxLocaleSupport.currentLanguageTag();
        for (SysDictTypeEntity type : activeTypes) {
            String verToken = UuidV7Util.nextId().toString();
            if (redis != null) {
                try {
                    redis.opsForValue().set(versionKey(tenantId, type.getDictCode()), verToken);
                } catch (Exception ex) {
                    log.warn("Failed to reset dict cache version on refresh for {}: {}", type.getDictCode(), ex.getMessage());
                }
            }
            List<DictItemVO> items = loadActiveItemsFromDb(tenantId, type.getDictCode(), localeTag);
            writeCache(tenantId, localeTag, type.getDictCode(), verToken, items);
        }
        return activeTypes.size();
    }

    private List<DictItemVO> loadActiveItemsFromDb(String tenantId, String dictCode, String localeTag) {
        SysDictTypeEntity type = dictTypeMapper.selectOne(new LambdaQueryWrapper<SysDictTypeEntity>()
                .eq(SysDictTypeEntity::getTenantId, tenantId)
                .eq(SysDictTypeEntity::getDictCode, dictCode));
        if (type == null || !EnableStatus.isActive(type.getStatus())) {
            return List.of();
        }
        List<SysDictItemEntity> items = dictItemMapper.selectList(new LambdaQueryWrapper<SysDictItemEntity>()
                .eq(SysDictItemEntity::getTenantId, tenantId)
                .eq(SysDictItemEntity::getDictCode, dictCode)
                .eq(SysDictItemEntity::getStatus, EnableStatus.ACTIVE.name())
                .orderByAsc(SysDictItemEntity::getSortOrder)
                .orderByAsc(SysDictItemEntity::getCreatedAt));
        List<DictItemVO> result = new ArrayList<>(items.size());
        for (SysDictItemEntity item : items) {
            String localizedLabel = CudxLocaleSupport.resolveLabel(
                    item.getItemLabel(), parseI18nLabels(item.getI18nLabels()), localeTag);
            result.add(new DictItemVO(
                    item.getDictCode(),
                    localizedLabel,
                    item.getItemValue(),
                    item.getTagType() != null ? item.getTagType() : "",
                    item.getCssClass() != null ? item.getCssClass() : "",
                    Boolean.TRUE.equals(item.getDefaultItem()),
                    item.getSortOrder() != null ? item.getSortOrder() : 0
            ));
        }
        return result;
    }

    private Map<String, String> parseI18nLabels(String rawJson) {
        Map<String, Object> raw = JsonSupport.readMap(objectMapper, rawJson);
        if (raw.isEmpty()) {
            return Map.of();
        }
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : raw.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                String v = String.valueOf(entry.getValue()).trim();
                if (!v.isEmpty()) {
                    result.put(entry.getKey().trim(), v);
                }
            }
        }
        return result;
    }

    private void clearDefaultFlag(String tenantId, String dictCode, UUID excludeId) {
        LambdaUpdateWrapper<SysDictItemEntity> wrapper = new LambdaUpdateWrapper<SysDictItemEntity>()
                .eq(SysDictItemEntity::getTenantId, tenantId)
                .eq(SysDictItemEntity::getDictCode, dictCode)
                .eq(SysDictItemEntity::getDefaultItem, true)
                .set(SysDictItemEntity::getDefaultItem, false);
        if (excludeId != null) {
            wrapper.ne(SysDictItemEntity::getId, excludeId);
        }
        dictItemMapper.update(wrapper);
    }

    private SysDictTypeEntity requireType(String tenantId, UUID id) {
        SysDictTypeEntity entity = dictTypeMapper.selectById(id);
        if (entity == null || !Objects.equals(tenantId, entity.getTenantId())) {
            // 字典类型不存在
            throw BusinessException.of(SystemErrorCode.DICT_TYPE_NOT_FOUND);
        }
        return entity;
    }

    private SysDictTypeEntity requireTypeByCode(String tenantId, String dictCode) {
        SysDictTypeEntity entity = dictTypeMapper.selectOne(new LambdaQueryWrapper<SysDictTypeEntity>()
                .eq(SysDictTypeEntity::getTenantId, tenantId)
                .eq(SysDictTypeEntity::getDictCode, dictCode));
        if (entity == null) {
            // 字典类型不存在：{0}
            throw BusinessException.of(SystemErrorCode.DICT_TYPE_NOT_FOUND_BY_CODE, dictCode);
        }
        return entity;
    }

    private long countItems(String tenantId, String dictCode) {
        return dictItemMapper.selectCount(new LambdaQueryWrapper<SysDictItemEntity>()
                .eq(SysDictItemEntity::getTenantId, tenantId)
                .eq(SysDictItemEntity::getDictCode, dictCode));
    }

    private DictTypeVO toTypeVO(SysDictTypeEntity entity, long itemCount) {
        return new DictTypeVO(
                entity.getId(),
                entity.getTenantId(),
                entity.getDictCode(),
                entity.getDictName(),
                entity.getStatus(),
                Boolean.TRUE.equals(entity.getSystemBuiltIn()),
                itemCount,
                entity.getRemark(),
                entity.getCreatedBy(),
                entity.getCreatedAt(),
                entity.getUpdatedBy(),
                entity.getUpdatedAt()
        );
    }

    /**
     * 定时补偿刷新因 Redis 短暂故障未能切换版本号的字典缓存，写入全新不可复用 UUIDv7 版本令牌，
     * 使所有实例在下一次读请求立即切至新版本恢复全局一致。
     */
    @Scheduled(fixedDelayString = "${cudx.system.dict-cache-retry-ms:15000}")
    public void retryPendingVersionRefreshes() {
        if (pendingVersionRefresh.isEmpty()) {
            return;
        }
        StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
        if (redis == null) {
            return;
        }
        for (String composite : new ArrayList<>(pendingVersionRefresh)) {
            int sep = composite.indexOf(':');
            if (sep <= 0 || sep >= composite.length() - 1) {
                pendingVersionRefresh.remove(composite);
                continue;
            }
            String tenantId = composite.substring(0, sep);
            String dictCode = composite.substring(sep + 1);
            try {
                String newToken = UuidV7Util.nextId().toString();
                redis.opsForValue().set(versionKey(tenantId, dictCode), newToken);
                pendingVersionRefresh.remove(composite);
                localBypassUntilMs.remove(composite);
                log.info("Compensated dict cache version refresh succeeded: tenant={}, dictCode={}", tenantId, dictCode);
            } catch (Exception ex) {
                log.warn("Compensated dict cache version refresh still failing: tenant={}, dictCode={}, err={}",
                        tenantId, dictCode, ex.getMessage());
            }
        }
    }

    private boolean isLocalBypassActive(String tenantId, String dictCode) {
        String key = tenantId + ":" + dictCode;
        Long until = localBypassUntilMs.get(key);
        if (until == null) {
            return false;
        }
        if (System.currentTimeMillis() >= until) {
            localBypassUntilMs.remove(key, until);
            return false;
        }
        return true;
    }

    private String resolveOrInitVersionToken(String tenantId, String dictCode) {
        StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
        if (redis == null) {
            return null;
        }
        String vKey = versionKey(tenantId, dictCode);
        try {
            String current = redis.opsForValue().get(vKey);
            if (StringUtils.hasText(current)) {
                return current;
            }
            // 版本键缺失（首次访问或 Redis 重启/淘汰）：以不可复用的全新 UUIDv7 原子 SETNX 初始化，绝不回滚复用到旧缓存
            String fresh = UuidV7Util.nextId().toString();
            Boolean created = redis.opsForValue().setIfAbsent(vKey, fresh);
            if (Boolean.TRUE.equals(created)) {
                return fresh;
            }
            String winner = redis.opsForValue().get(vKey);
            return StringUtils.hasText(winner) ? winner : fresh;
        } catch (Exception ex) {
            log.warn("Failed to resolve dict cache version for {}: {}", dictCode, ex.getMessage());
            return null;
        }
    }

    private List<DictItemVO> readCache(String tenantId, String localeTag, String dictCode, String versionToken) {
        StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
        if (redis == null) {
            return null;
        }
        try {
            String raw = redis.opsForValue().get(cacheKey(tenantId, localeTag, dictCode, versionToken));
            if (raw == null) {
                return null;
            }
            return objectMapper.readValue(raw, ITEM_LIST_TYPE);
        } catch (Exception ex) {
            log.warn("Failed to read dict cache for {}: {}", dictCode, ex.getMessage());
            return null;
        }
    }

    private void writeCache(
            String tenantId,
            String localeTag,
            String dictCode,
            String versionToken,
            List<DictItemVO> items
    ) {
        StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
        if (redis == null) {
            return;
        }
        try {
            String json = objectMapper.writeValueAsString(items != null ? items : List.of());
            redis.opsForValue().set(cacheKey(tenantId, localeTag, dictCode, versionToken), json, CACHE_TTL);
        } catch (Exception ex) {
            log.warn("Failed to write dict cache for {}: {}", dictCode, ex.getMessage());
        }
    }

    private void evictCache(String tenantId, String dictCode) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    doEvictCache(tenantId, dictCode);
                }
            });
        } else {
            doEvictCache(tenantId, dictCode);
        }
    }

    private void doEvictCache(String tenantId, String dictCode) {
        StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
        if (redis == null) {
            return;
        }
        String composite = tenantId + ":" + dictCode;
        try {
            // 切换为全新不可复用 UUIDv7 版本令牌，彻底隔离提交前启动的并发慢读回填
            String newToken = UuidV7Util.nextId().toString();
            redis.opsForValue().set(versionKey(tenantId, dictCode), newToken);
            pendingVersionRefresh.remove(composite);
            localBypassUntilMs.remove(composite);
        } catch (Exception ex) {
            log.error("Failed to rotate dict cache version for tenant={}, dictCode={}; enabling local DB bypass and queuing compensation: {}",
                    tenantId, dictCode, ex.getMessage());
            localBypassUntilMs.put(composite, System.currentTimeMillis() + BYPASS_WINDOW_MS);
            pendingVersionRefresh.add(composite);
            try {
                redis.delete(versionKey(tenantId, dictCode));
            } catch (Exception delEx) {
                log.warn("Fallback delete of dict version key also failed for {}: {}", dictCode, delEx.getMessage());
            }
        }
    }

    private String versionKey(String tenantId, String dictCode) {
        return VERSION_KEY_PREFIX + tenantId + ":" + dictCode;
    }

    private String cacheKey(String tenantId, String localeTag, String dictCode, String versionToken) {
        return CACHE_KEY_PREFIX + tenantId + ":" + localeTag + ":" + dictCode + ":v" + versionToken;
    }

    private String normalizeCode(String code) {
        if (!StringUtils.hasText(code)) {
            // 字典编码不能为空
            throw BusinessException.of(SystemErrorCode.DICT_CODE_REQUIRED);
        }
        return code.trim();
    }

    private String normalizeStatus(String status) {
        if (!StringUtils.hasText(status)) {
            return EnableStatus.ACTIVE.name();
        }
        try {
            return EnableStatus.parseOrDefault(status).name();
        } catch (IllegalArgumentException ex) {
            // 无效的字典状态：{0}
            throw BusinessException.of(SystemErrorCode.DICT_STATUS_INVALID, status);
        }
    }

    private String normalizeStatusNullable(String status) {
        return StringUtils.hasText(status) ? status.trim().toUpperCase(Locale.ROOT) : null;
    }

    private String currentTenant() {
        UserContext user = UserContextHolder.get();
        if (user != null && StringUtils.hasText(user.tenantId())) {
            return user.tenantId();
        }
        return TenantConstants.DEFAULT_TENANT;
    }

    private String currentUsername() {
        UserContext user = UserContextHolder.get();
        if (user != null && StringUtils.hasText(user.username())) {
            return user.username();
        }
        return "system";
    }
}
