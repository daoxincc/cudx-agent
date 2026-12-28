package com.cudx.cloud.common.security;

import java.util.List;

/**
 * 用户在指定激活组织下的动态权威权限快照（供系统服务签发、Redis 缓存与网关毫秒级校验共享）。
 *
 * @param version       复合权限版本号（{@code tenantVer:userVer}）
 * @param active        当前账号与激活组织任职是否依然有效（{@code false} 表示账号禁用/删除或该组织任职已撤除，网关立即返回 401）
 * @param admin         当前激活组织下是否具备管理员身份
 * @param activeOrgId   当前激活组织 ID（可为空串）
 * @param activeOrgCode 当前激活组织编码（可为空串）
 * @param dataScope     生效的数据权限范围枚举名
 * @param allowedOrgIds 允许访问的组织 ID 列表（当组织数超过内联阈值时仍可保留完整列表供引用存储）
 * @param allowedOrgRef 大组织集合内容寻址引用 ID（超阈值时非空）
 * @param roles         当前激活组织下的角色编码列表
 * @param permissions   当前激活组织下的功能权限码列表
 */
public record AuthScopeSnapshot(
        String version,
        boolean active,
        boolean admin,
        String activeOrgId,
        String activeOrgCode,
        String dataScope,
        List<String> allowedOrgIds,
        String allowedOrgRef,
        List<String> roles,
        List<String> permissions
) {

    /**
     * 构造会话权限失效（账号禁用/删除或当前激活组织任职已撤除）快照，供缓存防穿透与网关即时拦截。
     *
     * @param version 当前复合权限版本号
     * @return 失效快照对象
     */
    public static AuthScopeSnapshot revoked(String version) {
        return new AuthScopeSnapshot(
                version != null ? version : "0:0",
                false,
                false,
                "",
                "",
                DataScopeType.SELF.name(),
                List.of(),
                "",
                List.of(),
                List.of()
        );
    }
}
