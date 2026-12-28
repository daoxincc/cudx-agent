package com.cudx.cloud.common.security;

import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.exception.CommonErrorCode;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 统一数据权限校验与组织归属辅助工具（防止跨组织 IDOR 横向越权）。
 */
public final class DataScopeValidator {

    private DataScopeValidator() {
    }

    /**
     * 校验当前用户在激活组织下是否有权访问/操作目标记录（无有效认证上下文时按 Fail-Closed 策略拒绝）。
     *
     * @param targetOrgId     目标记录所属组织 ID（历史数据可为 {@code null}）
     * @param targetCreatorId 目标记录创建人/归属用户 ID 或用户名（可为 {@code null}）
     */
    public static void assertCanAccess(UUID targetOrgId, String targetCreatorId) {
        assertCanAccess(UserContextHolder.get(), targetOrgId, targetCreatorId);
    }

    /**
     * 校验指定用户在激活组织下是否有权访问/操作目标记录（无有效认证上下文时按 Fail-Closed 策略拒绝）。
     *
     * @param ctx             用户上下文
     * @param targetOrgId     目标记录所属组织 ID（历史数据可为 {@code null}）
     * @param targetCreatorId 目标记录创建人/归属用户 ID 或用户名（可为 {@code null}）
     */
    public static void assertCanAccess(UserContext ctx, UUID targetOrgId, String targetCreatorId) {
        if (ctx == null || !ctx.isAuthenticated()) {
            // 未登录或身份凭证无效，请重新登录
            throw BusinessException.of(CommonErrorCode.AUTH_UNAUTHENTICATED);
        }
        if (ctx.canAccessAllOrgs()) {
            return;
        }
        DataScopeType scope = ctx.effectiveDataScope();
        boolean isCreator = ctx.matchesCreator(targetCreatorId);
        UUID activeOrg = ctx.activeOrgUuid();
        if (scope == DataScopeType.SELF) {
            boolean sameOrg = targetOrgId == null || Objects.equals(targetOrgId, activeOrg);
            if (!isCreator || !sameOrg) {
                // 无权操作其他人员或组织的数据
                throw BusinessException.of(CommonErrorCode.DATA_SCOPE_SELF_DENIED);
            }
            return;
        }
        Set<UUID> allowed = ctx.allowedOrgUuids();
        if (targetOrgId != null) {
            boolean inAllowedOrgs = allowed.contains(targetOrgId);
            boolean ownInActiveOrg = isCreator && activeOrg != null && Objects.equals(targetOrgId, activeOrg);
            if (!inAllowedOrgs && !ownInActiveOrg) {
                // 无权访问或操作当前激活组织权限范围之外的数据
                throw BusinessException.of(CommonErrorCode.DATA_SCOPE_ORG_DENIED);
            }
        } else if (!isCreator) {
            // 无权访问或操作该数据
            throw BusinessException.of(CommonErrorCode.DATA_SCOPE_ACCESS_DENIED);
        }
    }

    /**
     * 判断指定用户在激活组织下是否有权访问/操作目标记录（不抛异常的布尔判定版本）。
     *
     * @param ctx             用户上下文
     * @param targetOrgId     目标记录所属组织 ID（历史数据可为 {@code null}）
     * @param targetCreatorId 目标记录创建人/归属用户 ID 或用户名（可为 {@code null}）
     * @return 有权访问返回 {@code true}，未认证或越权返回 {@code false}
     */
    public static boolean canAccess(UserContext ctx, UUID targetOrgId, String targetCreatorId) {
        if (ctx == null || !ctx.isAuthenticated()) {
            return false;
        }
        if (ctx.canAccessAllOrgs()) {
            return true;
        }
        boolean isCreator = ctx.matchesCreator(targetCreatorId);
        UUID activeOrg = ctx.activeOrgUuid();
        if (ctx.effectiveDataScope() == DataScopeType.SELF) {
            return isCreator && (targetOrgId == null || Objects.equals(targetOrgId, activeOrg));
        }
        Set<UUID> allowed = ctx.allowedOrgUuids();
        if (targetOrgId != null) {
            return allowed.contains(targetOrgId)
                    || (isCreator && activeOrg != null && Objects.equals(targetOrgId, activeOrg));
        }
        return isCreator;
    }

    /**
     * 校验并返回写入数据时应落库的归属组织 ID：未指定时默认取当前激活组织，显式指定时校验是否在允许范围内。
     * <p>
     * 当请求上下文缺失或未认证时按 Fail-Closed 策略拒绝写入。
     *
     * @param requestedOrgId 请求中显式指定的组织 ID（可为 {@code null}）
     * @return 最终允许写入的组织 UUID
     */
    public static UUID resolveWritableOrgId(UUID requestedOrgId) {
        UserContext ctx = UserContextHolder.get();
        if (ctx == null || !ctx.isAuthenticated()) {
            // 未登录或身份凭证无效，请重新登录
            throw BusinessException.of(CommonErrorCode.AUTH_UNAUTHENTICATED);
        }
        if (requestedOrgId == null) {
            return ctx.activeOrgUuid();
        }
        if (ctx.canAccessAllOrgs()) {
            return requestedOrgId;
        }
        if (ctx.effectiveDataScope() == DataScopeType.SELF) {
            if (!Objects.equals(requestedOrgId, ctx.activeOrgUuid())) {
                // 仅允许在当前激活组织下创建数据
                throw BusinessException.of(CommonErrorCode.DATA_SCOPE_CREATE_SELF_ONLY);
            }
            return requestedOrgId;
        }
        if (!ctx.allowedOrgUuids().contains(requestedOrgId)) {
            // 所选组织超出当前激活组织的数据权限范围
            throw BusinessException.of(CommonErrorCode.DATA_SCOPE_CREATE_ORG_DENIED);
        }
        return requestedOrgId;
    }
}
