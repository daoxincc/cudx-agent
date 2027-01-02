package com.cudx.cloud.file.service.impl;

import cn.hutool.core.util.StrUtil;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.file.dto.FileShareLinkResponse;
import com.cudx.cloud.file.entity.FileObjectEntity;
import com.cudx.cloud.file.enums.FileErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 临时文件分享票据签发与解析协作者。
 * <p>
 * 负责生成密码学随机分享票据、设置有限期缓存以及在下载分享流时校验与解析目标租户与文件 ID。
 */
@Slf4j
final class FileShareTicketSupport {

    private static final String SHARE_URL_PREFIX = "/api/v1/files/share/";
    private static final String SHARE_REDIS_KEY_PREFIX = "cudx:file:share:";
    private static final int SHARE_TICKET_BYTES = 32;
    private static final Pattern SAFE_TICKET_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{20,128}$");
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;

    /**
     * 分享票据解析结果。
     *
     * @param tenantId 目标文件所属租户 ID
     * @param fileId   目标文件主键 ID
     */
    record ShareTicketTarget(String tenantId, UUID fileId) {
    }

    /**
     * 构造方法，注入缓存客户端提供者。
     *
     * @param redisTemplateProvider 字符串缓存模板提供者
     */
    FileShareTicketSupport(ObjectProvider<StringRedisTemplate> redisTemplateProvider) {
        this.redisTemplateProvider = redisTemplateProvider;
    }

    /**
     * 为就绪文件签发限时分享链接并持久化票据映射。
     *
     * @param entity     文件元数据实体
     * @param ttlSeconds 有效秒数
     * @return 临时分享链接响应
     */
    FileShareLinkResponse createShareLink(FileObjectEntity entity, int ttlSeconds) {
        StringRedisTemplate redis = requireRedis();
        byte[] randomBytes = new byte[SHARE_TICKET_BYTES];
        SECURE_RANDOM.nextBytes(randomBytes);
        String ticket = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes);
        String payload = entity.getTenantId() + ":" + entity.getId();
        try {
            redis.opsForValue().set(SHARE_REDIS_KEY_PREFIX + ticket, payload, Duration.ofSeconds(ttlSeconds));
        } catch (Exception ex) {
            log.warn("持久化临时分享凭据失败，fileId={}：{}", entity.getId(), ex.getMessage());
            // 临时分享服务暂不可用，请稍后重试
            throw BusinessException.of(FileErrorCode.SHARE_SERVICE_UNAVAILABLE);
        }
        OffsetDateTime expiresAt = OffsetDateTime.now().plusSeconds(ttlSeconds);
        return new FileShareLinkResponse(
                entity.getId(),
                entity.getOriginalName(),
                SHARE_URL_PREFIX + ticket,
                ttlSeconds,
                expiresAt
        );
    }

    /**
     * 校验临时分享票据格式并从缓存解析出目标租户与文件 ID。
     *
     * @param ticket 临时分享票据
     * @return 解析得到的租户 ID 与文件 ID
     */
    ShareTicketTarget resolveTicket(String ticket) {
        if (StrUtil.isBlank(ticket) || !SAFE_TICKET_PATTERN.matcher(ticket.trim()).matches()) {
            // 分享链接无效或已过期
            throw BusinessException.of(FileErrorCode.SHARE_LINK_INVALID);
        }
        StringRedisTemplate redis = requireRedis();
        String payload;
        try {
            payload = redis.opsForValue().get(SHARE_REDIS_KEY_PREFIX + ticket.trim());
        } catch (Exception ex) {
            log.warn("查询临时分享凭据失败：{}", ex.getMessage());
            // 临时分享服务暂不可用，请稍后重试
            throw BusinessException.of(FileErrorCode.SHARE_SERVICE_UNAVAILABLE);
        }
        if (StrUtil.isBlank(payload)) {
            // 分享链接不存在或已过期
            throw BusinessException.of(FileErrorCode.SHARE_LINK_NOT_FOUND);
        }
        int sep = payload.lastIndexOf(':');
        if (sep <= 0 || sep >= payload.length() - 1) {
            // 分享链接无效或已过期
            throw BusinessException.of(FileErrorCode.SHARE_LINK_INVALID);
        }
        String tenantId = payload.substring(0, sep);
        UUID fileId;
        try {
            fileId = UUID.fromString(payload.substring(sep + 1));
        } catch (IllegalArgumentException ex) {
            // 分享链接无效或已过期
            throw BusinessException.of(FileErrorCode.SHARE_LINK_INVALID);
        }
        return new ShareTicketTarget(tenantId, fileId);
    }

    /**
     * 获取可用的缓存操作模板，不可用时按 Fail-Closed 策略抛出业务异常。
     *
     * @return 字符串缓存模板
     */
    private StringRedisTemplate requireRedis() {
        StringRedisTemplate redis = redisTemplateProvider != null ? redisTemplateProvider.getIfAvailable() : null;
        if (redis == null) {
            // 临时分享服务暂不可用，请稍后重试
            throw BusinessException.of(FileErrorCode.SHARE_SERVICE_UNAVAILABLE);
        }
        return redis;
    }
}
