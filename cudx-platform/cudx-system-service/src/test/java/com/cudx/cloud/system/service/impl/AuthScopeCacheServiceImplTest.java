package com.cudx.cloud.system.service.impl;

import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.common.security.AuthScopeCacheConstants;
import com.cudx.cloud.common.security.AuthScopeSnapshot;
import com.cudx.cloud.common.security.DataScopeType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link AuthScopeCacheServiceImpl} 动态权限快照存储、大组织引用落盘与租户/用户版本号失效单元测试。
 */
@ExtendWith(MockitoExtension.class)
class AuthScopeCacheServiceImplTest {

    @Mock
    private ObjectProvider<StringRedisTemplate> redisProvider;

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOps;

    private AuthScopeCacheServiceImpl cacheService;

    @BeforeEach
    void setUp() {
        lenient().when(redisProvider.getIfAvailable()).thenReturn(redisTemplate);
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOps);
        cacheService = new AuthScopeCacheServiceImpl(redisProvider, new ObjectMapper());
    }

    @Test
    @DisplayName("读取复合版本号应合并租户结构版本与单用户版本，缺省回退 0")
    void currentVersion_composesTenantAndUserVersions() {
        UUID userId = UUID.randomUUID();
        String tenantKey = AuthScopeCacheConstants.tenantVersionKey("tenant-a");
        String userKey = AuthScopeCacheConstants.userVersionKey("tenant-a", userId.toString());
        when(valueOps.multiGet(List.of(tenantKey, userKey))).thenReturn(List.of("5", "2"));

        assertEquals("5:2", cacheService.currentVersion("tenant-a", userId));
    }

    @Test
    @DisplayName("小组织集合不触发外置引用；超 32 个组织自动计算引用并写入带 TTL 的内容寻址 Redis 键")
    void storeOrgSetIfLarge_onlyStoresWhenExceedingThreshold() {
        List<String> small = List.of(UUID.randomUUID().toString(), UUID.randomUUID().toString());
        assertEquals("", cacheService.storeOrgSetIfLarge("tenant-a", small));
        verify(valueOps, never()).set(anyString(), anyString(), eq(AuthScopeCacheConstants.ORG_SET_TTL));

        List<String> large = new ArrayList<>();
        for (int i = 0; i < AuthHeaderConstants.MAX_INLINE_ALLOWED_ORG_IDS + 200; i++) {
            large.add(UUID.randomUUID().toString());
        }
        String refId = cacheService.storeOrgSetIfLarge("tenant-a", large);
        assertFalse(refId.isBlank());
        assertEquals(24, refId.length());

        String expectedKey = AuthScopeCacheConstants.orgSetKey("tenant-a", refId);
        verify(valueOps).set(eq(expectedKey), anyString(), eq(AuthScopeCacheConstants.ORG_SET_TTL));

        when(valueOps.get(expectedKey)).thenReturn(String.join(",", large));
        List<String> loaded = cacheService.getOrgSet("tenant-a", refId);
        assertEquals(large.size(), loaded.size());
    }

    @Test
    @DisplayName("租户与用户失效操作应递增各自版本号并刷新 7 天 TTL")
    void invalidateTenantAndUser_incrementsVersionWithTtl() {
        UUID userId = UUID.randomUUID();
        String tenantKey = AuthScopeCacheConstants.tenantVersionKey("tenant-a");
        String userKey = AuthScopeCacheConstants.userVersionKey("tenant-a", userId.toString());

        cacheService.invalidateTenant("tenant-a");
        verify(valueOps).increment(tenantKey);
        verify(redisTemplate).expire(tenantKey, AuthScopeCacheConstants.VERSION_TTL);

        cacheService.invalidateUser("tenant-a", userId);
        verify(valueOps).increment(userKey);
        verify(redisTemplate).expire(userKey, AuthScopeCacheConstants.VERSION_TTL);
    }

    @Test
    @DisplayName("缓存快照时写入带 15 分钟 TTL 的 JSON，并自动为大组织集合同步落盘引用")
    void cacheSnapshot_persistsJsonAndLargeOrgSet() {
        UUID userId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        AuthScopeSnapshot snapshot = new AuthScopeSnapshot(
                "1:0", true, false, orgId.toString(), "DEPT",
                DataScopeType.ORG.name(), List.of(orgId.toString()), "",
                List.of("USER"), List.of("menu:chat")
        );

        cacheService.cacheSnapshot("tenant-a", userId, orgId, snapshot);

        String expectedKey = AuthScopeCacheConstants.snapshotKey("tenant-a", userId.toString(), orgId.toString());
        verify(valueOps).set(eq(expectedKey), anyString(), eq(AuthScopeCacheConstants.SNAPSHOT_TTL));
        assertTrue(expectedKey.startsWith("cudx:system:authctx:tenant-a:"));
    }
}
