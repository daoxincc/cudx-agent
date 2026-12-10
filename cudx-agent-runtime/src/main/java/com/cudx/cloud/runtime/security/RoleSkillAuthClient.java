package com.cudx.cloud.runtime.security;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.runtime.client.SystemRbacHttpClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 运行期角色技能鉴权客户端。
 * <p>
 * 通过声明式 {@link SystemRbacHttpClient} 调用 {@code cudx-system-service} 解析当前用户角色集合对应的已授权技能白名单，
 * 采用 Fail-Closed（最小权限）策略：未传角色、角色未赋权或鉴权服务异常时均返回空集。
 */
@Service
public class RoleSkillAuthClient {

    private static final Logger log = LoggerFactory.getLogger(RoleSkillAuthClient.class);

    private final SystemRbacHttpClient systemClient;

    public RoleSkillAuthClient(SystemRbacHttpClient systemClient) {
        this.systemClient = systemClient;
    }

    public record SkillAccessScope(
            boolean isAdmin,
            Set<String> allowedSkillNames
    ) {
        public static SkillAccessScope empty() {
            return new SkillAccessScope(false, Set.of());
        }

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
            R<SystemRbacHttpClient.AllowedSkillsPayload> resp =
                    systemClient.resolveAllowedSkills(rolesHeader.trim());
            if (resp == null || resp.data() == null) {
                return SkillAccessScope.empty();
            }
            SystemRbacHttpClient.AllowedSkillsPayload payload = resp.data();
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
