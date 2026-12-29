package com.cudx.cloud.runtime.controller;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.runtime.enums.RuntimeErrorCode;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.runtime.nacos.NacosAiRegistryClient;
import com.cudx.cloud.runtime.security.RoleSkillAuthClient;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 技能与 AI 资产访问控制器（统一基于 {@link UserContextHolder} 与 {@link RequirePermission} 双重鉴权）。
 * <p>
 * 普通用户接口按当前已认证用户上下文角色解析已授权技能白名单过滤，未授权技能不可见、不可查看详情；
 * 管理端全量技能目录与扩展工具服务列表通过 {@code sys:skill:grant} 权限码严格受控。
 */
@Tag(name = "技能中心", description = "已授权技能列表、详情与提示词目录")
@RestController
@RequestMapping("/ai-registry")
public class NacosAiAssetController {

    private final NacosAiRegistryClient registryClient;
    private final RoleSkillAuthClient roleSkillAuthClient;

    /**
     * 构造技能与 AI 资产访问控制器。
     *
     * @param registryClient      Nacos AI 资产注册中心客户端
     * @param roleSkillAuthClient 角色技能权限客户端
     */
    public NacosAiAssetController(NacosAiRegistryClient registryClient,
                                  RoleSkillAuthClient roleSkillAuthClient) {
        this.registryClient = registryClient;
        this.roleSkillAuthClient = roleSkillAuthClient;
    }

    /** 查询当前用户角色已获授权可用的技能列表（技能中心与 AI 对话工作台共用） */
    @Operation(summary = "查询当前用户可用技能列表")
    @RequirePermission({"menu:skills", "menu:chat"})
    @GetMapping("/skills")
    public R<List<NacosAiRegistryClient.SkillSummary>> listSkills() {
        UserContext ctx = requireUser();
        RoleSkillAuthClient.SkillAccessScope scope = roleSkillAuthClient.resolveScope(joinRoles(ctx));
        if (scope.allowedSkillNames().isEmpty()) {
            return R.ok(List.of());
        }
        List<NacosAiRegistryClient.SkillSummary> filtered = registryClient.listOnlineSkills().stream()
                .filter(s -> scope.canUseSkill(s.name()))
                .toList();
        return R.ok(filtered);
    }

    /** 管理端：查询全量已上线技能目录（用于给各角色赋权） */
    @Operation(summary = "查询管理端全量技能目录")
    @RequirePermission("sys:skill:grant")
    @GetMapping("/admin/skills")
    public R<List<NacosAiRegistryClient.SkillSummary>> listAllSkillsForAdmin() {
        requireUser();
        return R.ok(registryClient.listOnlineSkills());
    }

    /** 查看指定技能的详情（仅允许查看已获授权的技能，或具备技能赋权管理权限时预览） */
    @Operation(summary = "查询技能详情")
    @RequirePermission("menu:skills")
    @GetMapping("/skills/{name}")
    public R<NacosAiRegistryClient.SkillDetail> getSkillDetail(@PathVariable("name") String name) {
        UserContext ctx = requireUser();
        RoleSkillAuthClient.SkillAccessScope scope = roleSkillAuthClient.resolveScope(joinRoles(ctx));
        boolean canGrant = ctx.admin() || ctx.hasAnyPermission("sys:skill:grant");
        if (!scope.canUseSkill(name) && !canGrant) {
            // 无权访问该技能
            throw BusinessException.of(RuntimeErrorCode.SKILL_ACCESS_DENIED);
        }
        return R.ok(registryClient.getSkillDetail(name));
    }

    /** 查询 Prompt 模板列表 */
    @Operation(summary = "查询提示词模板列表")
    @RequirePermission("menu:skills")
    @GetMapping("/prompts")
    public R<List<Map<String, Object>>> listPrompts() {
        requireUser();
        return R.ok(registryClient.listPrompts());
    }

    /** 查询已注册扩展工具服务列表（仅具备技能管理权限的角色可见） */
    @Operation(summary = "查询扩展工具服务列表")
    @RequirePermission("sys:skill:grant")
    @GetMapping("/mcp")
    public R<List<Map<String, Object>>> listMcpServers() {
        requireUser();
        return R.ok(registryClient.listMcpServers());
    }

    /**
     * 获取当前已认证用户上下文，缺失登录态时按 Fail-Closed 策略拒绝。
     *
     * @return 当前用户上下文
     */
    private UserContext requireUser() {
        UserContext ctx = UserContextHolder.get();
        if (ctx == null || !ctx.isAuthenticated()) {
            // 未登录或会话上下文缺失
            throw BusinessException.of(RuntimeErrorCode.SESSION_CONTEXT_MISSING);
        }
        return ctx;
    }

    /**
     * 将当前用户角色集合拼接为逗号分隔字符串供技能白名单解析使用。
     *
     * @param ctx 当前用户上下文
     * @return 逗号分隔的角色编码串
     */
    private String joinRoles(UserContext ctx) {
        return ctx.roles() != null ? String.join(",", ctx.roles()) : "";
    }
}
