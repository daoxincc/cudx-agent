package com.cudx.cloud.integration.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.support.SFunction;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.SafeOutboundHttpClient;
import com.cudx.cloud.common.security.UrlSafetyValidator;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.integration.config.IntegrationSecurityProperties;
import com.cudx.cloud.integration.enums.IntegrationEnableStatus;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 集成中心数据范围过滤与公共规范化辅助工具。
 * <p>
 * 统一收口外部系统、接口定义与调用日志的多租户/组织数据权限过滤、出站地址 SSRF 校验及基础字段规范化逻辑。
 */
final class IntegrationDataScopeSupport {

    private IntegrationDataScopeSupport() {
    }

    /**
     * 判断指定组织与创建人的记录是否在当前用户的数据范围权限内可见。
     *
     * @param user          当前用户上下文
     * @param recordOrgId   记录所属组织 ID
     * @param recordCreator 记录创建人标识
     * @return 是否有权访问
     */
    static boolean isVisibleToUser(UserContext user, UUID recordOrgId, String recordCreator) {
        if (user == null || !user.isAuthenticated()) {
            return false;
        }
        if (user.canAccessAllOrgs()) {
            return true;
        }
        boolean isCreator = user.matchesCreator(recordCreator);
        UUID activeOrg = user.activeOrgUuid();
        if (user.effectiveDataScope() == DataScopeType.SELF) {
            boolean sameOrg = recordOrgId == null || Objects.equals(recordOrgId, activeOrg);
            return isCreator && sameOrg;
        }
        Set<UUID> allowed = user.allowedOrgUuids();
        if (recordOrgId != null) {
            return allowed.contains(recordOrgId)
                    || (isCreator && activeOrg != null && Objects.equals(recordOrgId, activeOrg));
        }
        return isCreator;
    }

    /**
     * 为列表查询追加当前用户的数据范围过滤条件（支持 ALL / ORG / SELF 权限边界）。
     *
     * @param user         当前用户上下文
     * @param wrapper      MyBatis-Plus 查询条件包装器
     * @param orgIdCol     记录所属组织列引用
     * @param createdByCol 记录创建人列引用
     * @param <T>          实体类型
     */
    static <T> void applyDataScope(
            UserContext user,
            LambdaQueryWrapper<T> wrapper,
            SFunction<T, UUID> orgIdCol,
            SFunction<T, String> createdByCol
    ) {
        if (user == null || !user.isAuthenticated()) {
            wrapper.apply("1 = 0");
            return;
        }
        if (user.canAccessAllOrgs()) {
            return;
        }
        UUID activeOrg = user.activeOrgUuid();
        if (user.effectiveDataScope() == DataScopeType.SELF) {
            applySelfFilter(user, wrapper, orgIdCol, createdByCol);
            return;
        }
        Set<UUID> allowed = user.allowedOrgUuids();
        if (allowed.isEmpty()) {
            applySelfFilter(user, wrapper, orgIdCol, createdByCol);
            return;
        }
        wrapper.and(w -> w.in(orgIdCol, allowed)
                .or(own -> {
                    own.and(c -> c.eq(createdByCol, operatorName(user))
                            .or().eq(createdByCol, user.userId()));
                    if (activeOrg != null) {
                        own.and(o -> o.isNull(orgIdCol).or().eq(orgIdCol, activeOrg));
                    } else {
                        own.isNull(orgIdCol);
                    }
                }));
    }

    /**
     * 根据安全模式执行出站 URL SSRF 校验（严格公网模式或受控内网端点模式）。
     *
     * @param securityProperties 安全配置属性
     * @param url                待校验的目标 URL
     */
    static void validateOutboundUrl(IntegrationSecurityProperties securityProperties, String url) {
        // 按配置区分严格公网校验（禁止私网/回环）与受控端点校验
        if (securityProperties.isStrictExternalOnly()) {
            UrlSafetyValidator.validateExternalUrl(url);
        } else {
            UrlSafetyValidator.validateControlledEndpointUrl(url);
        }
    }

    /**
     * 将超时毫秒数钳制在系统允许的安全区间内，空值或非正数时使用兜底值。
     *
     * @param securityProperties 安全配置属性
     * @param rawTimeoutMs       原始超时毫秒数
     * @param fallback           默认值
     * @return 安全范围内的超时毫秒数
     */
    static int clampTimeoutMs(IntegrationSecurityProperties securityProperties, Integer rawTimeoutMs, int fallback) {
        if (rawTimeoutMs == null || rawTimeoutMs <= 0) {
            return fallback;
        }
        int clamped = SafeOutboundHttpClient.clampTimeout(rawTimeoutMs);
        return Math.min(clamped, securityProperties.getMaxTimeoutMs());
    }

    /**
     * 规范化启用/停用状态值（仅明确为 DISABLED 时返回停用，其余默认启用）。
     *
     * @param status 原始状态文本
     * @return 规范化后的状态枚举名
     */
    static String normalizeStatus(String status) {
        return IntegrationEnableStatus.DISABLED.name().equalsIgnoreCase(status)
                ? IntegrationEnableStatus.DISABLED.name()
                : IntegrationEnableStatus.ENABLED.name();
    }

    /**
     * 规范化租户标识，为空白时回退默认租户。
     *
     * @param tenantId 原始租户 ID
     * @return 规范化后的租户 ID
     */
    static String normalizeTenant(String tenantId) {
        return (tenantId == null || tenantId.isBlank()) ? TenantConstants.DEFAULT_TENANT : tenantId.trim();
    }

    /**
     * 提取用于审计与数据归属的操作人名称（优先用户名，其次用户 ID，无上下文时返回 system）。
     *
     * @param user 用户上下文
     * @return 操作人标识
     */
    static String operatorName(UserContext user) {
        if (user == null) {
            return "system";
        }
        return (user.username() != null && !user.username().isBlank()) ? user.username() : user.userId();
    }

    /**
     * 为查询追加“仅本人创建且在当前激活组织内”的 SELF 数据范围条件。
     *
     * @param user         当前用户上下文
     * @param wrapper      查询条件包装器
     * @param orgIdCol     记录所属组织列引用
     * @param createdByCol 记录创建人列引用
     * @param <T>          实体类型
     */
    private static <T> void applySelfFilter(
            UserContext user,
            LambdaQueryWrapper<T> wrapper,
            SFunction<T, UUID> orgIdCol,
            SFunction<T, String> createdByCol
    ) {
        wrapper.and(w -> w.eq(createdByCol, operatorName(user))
                .or().eq(createdByCol, user.userId()));
        UUID activeOrg = user.activeOrgUuid();
        if (activeOrg != null) {
            wrapper.and(w -> w.isNull(orgIdCol).or().eq(orgIdCol, activeOrg));
        }
    }
}
