package com.cudx.cloud.system.service;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/**
 * 用户 ID -> 用户名称 Redis 缓存加速服务。
 * <p>
 * 维护 Redis Hash {@code cudx:sys:user:name}，支持批量 {@code HMGET} 读取、缓存未命中自动回源 DB 并回填，
 * 以及用户增删改时的实时同步与 Redis 异常平滑降级。
 */
public interface UserNameCacheService {

    /** 预热全量用户 ID -> 名称映射到 Redis */
    void warmUpAll();

    /** 写入或更新单个用户名称缓存 */
    void putUserName(UUID userId, String displayName);

    /** 删除单个用户名称缓存 */
    void evictUserName(UUID userId);

    /**
     * 批量按用户 ID 查询用户名称：
     * 优先从 Redis Hash 批量获取，未命中部分回源数据库并自动回填缓存。
     */
    Map<UUID, String> batchGetUserNames(Collection<UUID> userIds);
}
