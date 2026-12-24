package com.cudx.cloud.system.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.cudx.cloud.system.entity.SysRolePermissionEntity;
import com.cudx.cloud.system.entity.SysUserEntity;
import com.cudx.cloud.system.mapper.SysRolePermissionMapper;
import com.cudx.cloud.system.mapper.SysUserMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.type.ObjectTypeHandler;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.ObjectMapper;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link RolePermissionCacheServiceImpl} 与 {@link UserNameCacheServiceImpl} 缓存服务单元测试。
 */
@ExtendWith(MockitoExtension.class)
class SystemCacheServicesTest {

    @Mock
    private ObjectProvider<StringRedisTemplate> redisProvider;
    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private HashOperations<String, Object, Object> hashOps;
    @Mock
    private SysRolePermissionMapper rolePermissionMapper;
    @Mock
    private SysUserMapper userMapper;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeAll
    static void initMybatisLambdaCache() {
        MybatisConfiguration config = new MybatisConfiguration();
        config.getTypeHandlerRegistry().register(UUID.class, ObjectTypeHandler.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), SysRolePermissionEntity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), SysUserEntity.class);
    }

    @Test
    @DisplayName("RolePermissionCacheService 应支持 Redis 命中、部分回源 DB 回填、异常降级与缓存驱逐")
    void rolePermissionCache_hitMissFallbackAndEvict() {
        RolePermissionCacheServiceImpl cache =
                new RolePermissionCacheServiceImpl(redisProvider, rolePermissionMapper, objectMapper);

        assertTrue(cache.getPermissionsForRoles("default", List.of()).isEmpty());

        // Redis 不可用直接回源 DB
        SysRolePermissionEntity dbPerm = new SysRolePermissionEntity();
        dbPerm.setRoleCode("OPS");
        dbPerm.setPermCode("sys:job:view");
        when(redisProvider.getIfAvailable()).thenReturn(null);
        when(rolePermissionMapper.selectList(any())).thenReturn(List.of(dbPerm));
        assertEquals(List.of("sys:job:view"), cache.getPermissionsForRoles("default", List.of("OPS")));

        // Redis 部分命中 + 部分未命中回源回填
        when(redisProvider.getIfAvailable()).thenReturn(redisTemplate);
        when(redisTemplate.opsForHash()).thenReturn(hashOps);
        when(hashOps.multiGet(anyString(), anyCollection())).thenReturn(Arrays.asList("[\"menu:chat\"]", null));
        List<String> merged = cache.getPermissionsForRoles("default", List.of("USER", "OPS"));
        assertEquals(List.of("menu:chat", "sys:job:view"), merged);
        verify(hashOps).putAll(anyString(), any(Map.class));

        // 驱逐单角色与全租户
        cache.evictRole("default", "");
        cache.evictRole("default", "OPS");
        cache.evictAll("default");
        verify(hashOps).delete("cudx:sys:role-perms:default", "OPS");
        verify(redisTemplate).delete("cudx:sys:role-perms:default");
    }

    @Test
    @DisplayName("UserNameCacheService 应支持全量预热、单条读写驱逐及批量查询回源回填")
    void userNameCache_warmUpPutEvictAndBatchGet() {
        UserNameCacheServiceImpl cache = new UserNameCacheServiceImpl(redisTemplate, userMapper);
        when(redisTemplate.opsForHash()).thenReturn(hashOps);

        UUID u1 = UUID.randomUUID();
        UUID u2 = UUID.randomUUID();
        SysUserEntity e1 = new SysUserEntity();
        e1.setId(u1);
        e1.setUsername("alice");
        e1.setNickname("爱丽丝");
        SysUserEntity e2 = new SysUserEntity();
        e2.setId(u2);
        e2.setUsername("bob");

        when(userMapper.selectList(any())).thenReturn(List.of(e1, e2));
        cache.warmUpAll();
        verify(hashOps).putAll(anyString(), any(Map.class));

        cache.putUserName(u1, "新昵称");
        cache.evictUserName(u1);
        verify(hashOps).put("cudx:sys:user:name", u1.toString(), "新昵称");
        verify(hashOps).delete("cudx:sys:user:name", u1.toString());

        assertTrue(cache.batchGetUserNames(List.of()).isEmpty());

        when(hashOps.multiGet(anyString(), anyCollection())).thenReturn(Arrays.asList("爱丽丝", null));
        when(userMapper.selectList(any())).thenReturn(List.of(e2));
        Map<UUID, String> names = cache.batchGetUserNames(List.of(u1, u2));
        assertEquals("爱丽丝", names.get(u1));
        assertEquals("bob", names.get(u2));
    }
}
