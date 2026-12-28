package com.cudx.cloud.common.security;

import java.util.Set;

/**
 * 大组织集合外置引用（{@code X-Allowed-Org-Ref}）展开解析器。
 * <p>
 * 当网关透传 {@code X-Allowed-Org-Ref} 替代超长 {@code X-Allowed-Org-Ids} 时，
 * 由下游微服务透明解析为完整的允许访问组织 UUID 字符串集合。
 */
@FunctionalInterface
public interface AllowedOrgRefResolver {

    /**
     * 按租户标识与内容寻址引用 ID 解析允许访问的组织 UUID 字符串集合。
     *
     * @param tenantId 租户标识
     * @param refId    内容寻址引用 ID
     * @return 解析得到的不可变组织 UUID 字符串集合；解析失败或未命中时返回空集合（Fail-Closed）
     */
    Set<String> resolve(String tenantId, String refId);
}
