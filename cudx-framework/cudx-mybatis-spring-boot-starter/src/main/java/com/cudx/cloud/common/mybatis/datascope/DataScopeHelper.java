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

    /** 私有构造器，禁止外部实例化 */
    private DataScopeHelper() {
    }

    /**
     * 向 {@link LambdaQueryWrapper} 注入基于当前激活组织的数据权限过滤条件。
     * <p>
     * 遵循 Fail-Closed 原则：无有效认证上下文时注入 {@code 1 = 0} 阻断查询；
     * 自定义范围（{@code CUSTOM}）未包含当前激活组织时，仍允许查看本人在当前激活组织创建的记录，避免“新建即不可见”死锁。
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
        apply(wrapper, UserContextHolder.get(), orgColumn, userColumn);
    }

    /**
     * 向 {@link LambdaQueryWrapper} 注入基于指定用户上下文的数据权限过滤条件。
     *
     * @param wrapper    MyBatis-Plus Lambda 查询包装器
     * @param ctx        指定用户上下文（未认证或为空时注入 {@code 1 = 0} 阻断查询）
     * @param orgColumn  组织 ID 字段方法引用（{@link UUID} 类型，可为 {@code null}）
     * @param userColumn 创建人/归属用户 ID 字段方法引用（{@link String} 类型，可为 {@code null}）
     * @param <T>        实体类型
     */
    public static <T> void apply(
            LambdaQueryWrapper<T> wrapper,
            UserContext ctx,
            SFunction<T, UUID> orgColumn,
            SFunction<T, String> userColumn) {
        if (ctx == null || !ctx.isAuthenticated()) {
            wrapper.apply("1 = 0");
            return;
        }
        if (ctx.canAccessAllOrgs()) {
            return;
        }
        DataScopeType scope = ctx.effectiveDataScope();
        UUID activeOrg = ctx.activeOrgUuid();
        if (scope == DataScopeType.SELF) {
            applySelfFilter(wrapper, orgColumn, userColumn, ctx);
            return;
        }
        Set<UUID> allowedOrgs = ctx.allowedOrgUuids();
        if (allowedOrgs.isEmpty()) {
            applySelfFilter(wrapper, orgColumn, userColumn, ctx);
            return;
        }
        if (orgColumn != null) {
            if (userColumn != null) {
                boolean includeActiveOwn = activeOrg != null && !allowedOrgs.contains(activeOrg);
                wrapper.and(w -> w.in(orgColumn, allowedOrgs)
                        .or(own -> {
                            applyCreatorCondition(own, userColumn, ctx);
                            if (includeActiveOwn) {
                                own.and(ow -> ow.eq(orgColumn, activeOrg).or().isNull(orgColumn));
                            } else {
                                own.isNull(orgColumn);
                            }
                        }));
            } else {
                wrapper.in(orgColumn, allowedOrgs);
            }
            return;
        }
        if (userColumn != null) {
            applyCreatorCondition(wrapper, userColumn, ctx);
        } else {
            wrapper.apply("1 = 0");
        }
    }

    /**
     * 注入仅本人数据权限条件（兼容 {@code userId}/{@code username} 创建人标识，并严格限定在当前激活组织或空组织历史记录内）。
     *
     * @param wrapper    查询包装器
     * @param orgColumn  组织列引用
     * @param userColumn 创建人列引用
     * @param ctx        当前用户上下文
     * @param <T>        实体类型
     */
    private static <T> void applySelfFilter(
            LambdaQueryWrapper<T> wrapper,
            SFunction<T, UUID> orgColumn,
            SFunction<T, String> userColumn,
            UserContext ctx) {
        UUID activeOrg = ctx.activeOrgUuid();
        wrapper.and(w -> {
            if (userColumn != null) {
                applyCreatorCondition(w, userColumn, ctx);
            } else {
                w.apply("1 = 0");
            }
            if (orgColumn != null) {
                if (activeOrg != null) {
                    w.and(ow -> ow.eq(orgColumn, activeOrg).or().isNull(orgColumn));
                } else {
                    w.isNull(orgColumn);
                }
            }
        });
    }

    /**
     * 注入创建人匹配条件（与 {@link UserContext#matchesCreator(String)} 对齐，兼容存量存储 {@code username} 的历史记录）。
     *
     * @param wrapper    查询包装器
     * @param userColumn 创建人列引用
     * @param ctx        当前用户上下文
     * @param <T>        实体类型
     */
    private static <T> void applyCreatorCondition(
            LambdaQueryWrapper<T> wrapper,
            SFunction<T, String> userColumn,
            UserContext ctx) {
        String userId = ctx.userId() != null ? ctx.userId().trim() : "";
        String username = ctx.username() != null ? ctx.username().trim() : "";
        if (!username.isEmpty() && !username.equals(userId)) {
            wrapper.and(cw -> cw.eq(userColumn, userId).or().eq(userColumn, username));
        } else {
            wrapper.eq(userColumn, userId);
        }
    }
}
