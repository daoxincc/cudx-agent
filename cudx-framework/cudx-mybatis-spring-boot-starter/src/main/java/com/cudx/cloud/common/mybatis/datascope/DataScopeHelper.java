package com.cudx.cloud.common.mybatis.datascope;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.support.SFunction;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;

import java.util.Set;
import java.util.UUID;

/**
 * MyBatis-Plus 统一数据权限条件注入助手（基于当前激活组织 {@link UserContext} 自动拼接过滤条件）。
 */
public final class DataScopeHelper {

    private DataScopeHelper() {
    }

    /**
     * 向 {@link LambdaQueryWrapper} 注入基于当前激活组织的数据权限过滤条件。
     *
     * @param wrapper    MyBatis-Plus Lambda 查询包装器
     * @param orgColumn  组织 ID 字段方法引用（{@link UUID} 类型）
     * @param userColumn 创建人/归属用户 ID 字段方法引用（{@link String} 类型，可为 {@code null}）
     * @param <T>        实体类型
     */
    public static <T> void apply(
            LambdaQueryWrapper<T> wrapper,
            SFunction<T, UUID> orgColumn,
            SFunction<T, String> userColumn) {
        UserContext ctx = UserContextHolder.get();
        if (ctx == null || !ctx.isAuthenticated() || ctx.canAccessAllOrgs()) {
            return;
        }
        DataScopeType scope = ctx.effectiveDataScope();
        if (scope == DataScopeType.SELF) {
            UUID activeOrg = ctx.activeOrgUuid();
            wrapper.and(w -> {
                if (userColumn != null) {
                    w.eq(userColumn, ctx.userId());
                } else {
                    w.apply("1 = 0");
                }
                if (activeOrg != null && orgColumn != null) {
                    w.and(ow -> ow.eq(orgColumn, activeOrg).or().isNull(orgColumn));
                }
            });
            return;
        }
        Set<UUID> allowedOrgs = ctx.allowedOrgUuids();
        if (allowedOrgs.isEmpty()) {
            if (userColumn != null) {
                wrapper.eq(userColumn, ctx.userId());
            } else {
                wrapper.apply("1 = 0");
            }
            return;
        }
        if (orgColumn != null) {
            wrapper.in(orgColumn, allowedOrgs);
        }
    }
}
