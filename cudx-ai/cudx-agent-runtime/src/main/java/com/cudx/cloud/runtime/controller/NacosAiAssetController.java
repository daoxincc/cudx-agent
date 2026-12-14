package com.cudx.cloud.runtime.controller;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.runtime.nacos.NacosAiRegistryClient;
import com.cudx.cloud.runtime.security.RoleSkillAuthClient;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

/**
 * 技能与 AI 资产访问控制器（带角色级 RBAC 权限过滤）。
 * <p>
 * 普通用户接口严格按 {@code X-User-Roles} 请求头解析出的已授权技能白名单过滤，
 * 未授权技能不可见、不可查看详情；管理接口仅对管理员角色开放全量技能目录用于角色赋权。
 */
@Tag(name = "技能中心", description = "已授权技能列表、详情与提示词目录")
@RestController
@RequestMapping("/api/v1/ai-registry")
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

    /** 查询当前用户角色已获授权可用的技能列表 */
    @GetMapping("/skills")
    public R<List<NacosAiRegistryClient.SkillSummary>> listSkills(
            @RequestHeader(value = "X-User-Roles", required = false) String userRoles) {
        RoleSkillAuthClient.SkillAccessScope scope = roleSkillAuthClient.resolveScope(userRoles);
        if (scope.allowedSkillNames().isEmpty()) {
            return R.ok(List.of());
        }
        List<NacosAiRegistryClient.SkillSummary> filtered = registryClient.listOnlineSkills().stream()
                .filter(s -> scope.canUseSkill(s.name()))
                .toList();
        return R.ok(filtered);
    }

    /** 管理端：查询全量已上线技能目录（仅管理员角色可用于给各角色赋权） */
    @GetMapping("/admin/skills")
    public R<List<NacosAiRegistryClient.SkillSummary>> listAllSkillsForAdmin(
            @RequestHeader(value = "X-User-Roles", required = false) String userRoles) {
        RoleSkillAuthClient.SkillAccessScope scope = roleSkillAuthClient.resolveScope(userRoles);
        if (!scope.isAdmin()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅管理员可查看全量技能目录");
        }
        return R.ok(registryClient.listOnlineSkills());
    }

    /** 查看指定技能的详情（仅允许查看已获授权的技能，或管理员在授权管理时预览） */
    @GetMapping("/skills/{name}")
    public R<NacosAiRegistryClient.SkillDetail> getSkillDetail(
            @PathVariable("name") String name,
            @RequestHeader(value = "X-User-Roles", required = false) String userRoles) {
        RoleSkillAuthClient.SkillAccessScope scope = roleSkillAuthClient.resolveScope(userRoles);
        if (!scope.canUseSkill(name) && !scope.isAdmin()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问该技能");
        }
        return R.ok(registryClient.getSkillDetail(name));
    }

    /** 查询 Prompt 模板列表 */
    @GetMapping("/prompts")
    public R<List<Map<String, Object>>> listPrompts() {
        return R.ok(registryClient.listPrompts());
    }

    /** 查询已注册 MCP Server 列表（仅管理员可见） */
    @GetMapping("/mcp")
    public R<List<Map<String, Object>>> listMcpServers(
            @RequestHeader(value = "X-User-Roles", required = false) String userRoles) {
        RoleSkillAuthClient.SkillAccessScope scope = roleSkillAuthClient.resolveScope(userRoles);
        if (!scope.isAdmin()) {
            return R.ok(List.of());
        }
        return R.ok(registryClient.listMcpServers());
    }
}
