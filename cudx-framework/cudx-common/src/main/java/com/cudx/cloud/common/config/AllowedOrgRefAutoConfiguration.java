package com.cudx.cloud.common.config;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.AllowedOrgRefResolver;
import com.cudx.cloud.common.security.AuthScopeCacheConstants;
import com.cudx.cloud.common.security.CachingAllowedOrgRefResolver;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.cloud.client.loadbalancer.LoadBalancerInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.client.RestClient;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 大组织集合外置引用（{@code X-Allowed-Org-Ref}）自动装配。
 * <p>
 * 优先使用微服务本地已注入的 {@link StringRedisTemplate} 直读 Redis 内容寻址缓存；
 * 对未引入 Redis 依赖的微服务或 Redis 短时异常场景，自动降级通过负载均衡 {@link RestClient}
 * 回源调用 {@code cudx-system-service} 内部端点，并统一在外层套用不可变本地内存缓存。
 */
@Slf4j
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class AllowedOrgRefAutoConfiguration {

    private static final String SYSTEM_ORG_SET_URI =
            "http://cudx-system-service/api/v1/system/internal/auth/org-set/{tenantId}/{refId}";

    private static final ParameterizedTypeReference<R<List<String>>> ORG_SET_RESPONSE_TYPE =
            new ParameterizedTypeReference<>() {
            };

    /**
     * 内部函数式加载器，仅在类路径存在 {@link StringRedisTemplate} 时由独立子配置装配。
     */
    @FunctionalInterface
    interface RedisOrgSetLoader {

        /**
         * 尝试从 Redis 读取逗号分隔的大组织集合文本。
         *
         * @param redisKey 完整 Redis 键
         * @return 命中时返回逗号分隔字符串，未命中或异常时返回 {@code null}
         */
        String loadCsv(String redisKey);
    }

    /**
     * 仅在微服务引入 {@code spring-data-redis} 时加载的 Redis 直读配置，避免污染无 Redis 微服务类加载。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(StringRedisTemplate.class)
    static class RedisLoaderConfiguration {

        /**
         * 注册基于 {@link StringRedisTemplate} 的 Redis 直读加载器。
         *
         * @param redisTemplateProvider Redis 字符串模板提供者
         * @return Redis 直读加载器
         */
        @Bean
        @ConditionalOnMissingBean
        RedisOrgSetLoader redisOrgSetLoader(ObjectProvider<StringRedisTemplate> redisTemplateProvider) {
            return redisKey -> {
                StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
                if (redis == null) {
                    return null;
                }
                try {
                    return redis.opsForValue().get(redisKey);
                } catch (Exception ex) {
                    log.warn("Failed to read allowed org set from Redis key={}: {}", redisKey, ex.getMessage());
                    return null;
                }
            };
        }
    }

    /**
     * 注册默认的大组织集合引用解析器（不可变本地缓存 + Redis 直读优先 + 内部 HTTP 回源兜底）。
     *
     * @param redisLoaderProvider Redis 直读加载器提供者（可为空）
     * @param lbProvider          Spring Cloud 负载均衡拦截器提供者（可为空）
     * @return 大组织集合外置引用解析器
     */
    @Bean
    @ConditionalOnMissingBean
    public AllowedOrgRefResolver allowedOrgRefResolver(
            ObjectProvider<RedisOrgSetLoader> redisLoaderProvider,
            ObjectProvider<LoadBalancerInterceptor> lbProvider
    ) {
        RestClient.Builder builder = RestClient.builder();
        lbProvider.ifAvailable(builder::requestInterceptor);
        RestClient restClient = builder.build();
        RedisOrgSetLoader redisLoader = redisLoaderProvider.getIfAvailable();

        AllowedOrgRefResolver composite = (tenantId, refId) -> {
            String normalizedTenant = AuthScopeCacheConstants.normalizeTenant(tenantId);
            String redisKey = AuthScopeCacheConstants.orgSetKey(normalizedTenant, refId);
            if (redisLoader != null) {
                String csv = redisLoader.loadCsv(redisKey);
                if (csv != null && !csv.isBlank()) {
                    return splitCsvToSet(csv);
                }
            }
            return fetchFromSystemService(restClient, normalizedTenant, refId);
        };
        return new CachingAllowedOrgRefResolver(composite);
    }

    /**
     * 通过内部 HTTP 接口从 {@code cudx-system-service} 回源读取大组织集合。
     *
     * @param restClient 负载均衡 RestClient
     * @param tenantId   规范化租户标识
     * @param refId      内容寻址引用 ID
     * @return 解析到的组织 UUID 集合；异常时 Fail-Closed 返回空集
     */
    private Set<String> fetchFromSystemService(RestClient restClient, String tenantId, String refId) {
        try {
            R<List<String>> response = restClient.get()
                    .uri(SYSTEM_ORG_SET_URI, tenantId, refId)
                    .retrieve()
                    .body(ORG_SET_RESPONSE_TYPE);
            if (response == null || response.data() == null || response.data().isEmpty()) {
                return Set.of();
            }
            Set<String> result = new LinkedHashSet<>();
            for (String id : response.data()) {
                if (id != null && !id.isBlank()) {
                    result.add(id.trim());
                }
            }
            return Set.copyOf(result);
        } catch (Exception ex) {
            log.warn("Failed to resolve allowed org set via system service (tenantId={}, refId={}): {}",
                    tenantId, refId, ex.getMessage());
            return Set.of();
        }
    }

    /**
     * 拆分逗号分隔组织 ID 串为不可变集合。
     *
     * @param csv 逗号分隔串
     * @return 不可变集合
     */
    private Set<String> splitCsvToSet(String csv) {
        Set<String> result = new LinkedHashSet<>();
        for (String item : csv.split(",")) {
            if (!item.isBlank()) {
                result.add(item.trim());
            }
        }
        return Set.copyOf(result);
    }
}
