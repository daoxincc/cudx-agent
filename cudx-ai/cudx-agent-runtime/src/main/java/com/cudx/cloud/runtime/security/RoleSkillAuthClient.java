package com.cudx.cloud.runtime.security;

import com.cudx.cloud.api.system.client.SystemRbacClient;
import com.cudx.cloud.api.system.dto.AllowedSkillsPayload;
import com.cudx.cloud.common.api.R;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 运行期角色技能鉴权客户端。
 * <p>
 * 通过声明式 {@link SystemRbacClient} 调用 {@code cudx-system-service} 解析当前用户角色集合对应的已授权技能白名单，
 * 采用 Fail-Closed（最小权限）策略：未传角色、角色未赋权或鉴权服务异常时均返回空集。
 */
@Service
public class RoleSkillAuthClient {

    private static final Logger log = LoggerFactory.getLogger(RoleSkillAuthClient.class);

    private final SystemRbacClient systemClient;

    /**
     * 构造运行期角色技能鉴权客户端。
     *
     * @param systemClient 系统 RBAC 服务声明式 HTTP 客户端
     */
    public RoleSkillAuthClient(SystemRbacClient systemClient) {
        this.systemClient = systemClient;
    }

    /**
     * 用户角色的技能访问权限范围。
     *
     * @param isAdmin           是否为管理员角色
     * @param allowedSkillNames 允许访问的技能名称集合
     */
    public record SkillAccessScope(
            boolean isAdmin,
            Set<String> allowedSkillNames
    ) {
        /**
         * 返回默认无任何技能权限的空范围实例（Fail-Closed）。
         *
         * @return 空权限范围
         */
        public static SkillAccessScope empty() {
            return new SkillAccessScope(false, Set.of());
        }

        /**
         * 判断当前权限范围是否允许使用指定技能。
         *
         * @param skillName 技能名称
         * @return 若允许使用则返回 true，否则返回 false
         */
        public boolean canUseSkill(String skillName) {
            return skillName != null && allowedSkillNames.contains(skillName.trim());
        }
    }

    /**
     * 解析请求头 {@code X-User-Roles} 对应的技能权限范围。
     *
     * @param rolesHeader 逗号分隔的角色编码（如 {@code DEVELOPER} 或 {@code DEVELOPER,ANALYST}）
     * @return 权限范围（Fail-Closed）
     */
    public SkillAccessScope resolveScope(String rolesHeader) {
        if (rolesHeader == null || rolesHeader.isBlank()) {
            return SkillAccessScope.empty();
        }
        try {
            R<AllowedSkillsPayload> resp =
                    systemClient.resolveAllowedSkills(rolesHeader.trim());
            if (resp == null || resp.data() == null) {
                return SkillAccessScope.empty();
            }
            AllowedSkillsPayload payload = resp.data();
            Set<String> allowed = payload.skillNames() != null
                    ? new LinkedHashSet<>(payload.skillNames())
                    : Set.of();
            return new SkillAccessScope(payload.isAdmin(), Set.copyOf(allowed));
        } catch (Exception ex) {
            log.warn("Failed to resolve allowed skills for roles [{}], failing closed: {}", rolesHeader, ex.getMessage());
            return SkillAccessScope.empty();
        }
    }
}
