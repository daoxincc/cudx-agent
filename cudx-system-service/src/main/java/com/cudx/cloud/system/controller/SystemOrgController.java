package com.cudx.cloud.system.controller;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.system.service.SystemOrgService;
import com.cudx.cloud.system.service.SystemRbacService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * 系统管理 — 组织机构树管理接口。
 */
@Tag(name = "组织机构管理", description = "组织机构上下级树形结构维护（自动维护 parentIds 祖先路径）")
@RestController
@RequestMapping("/api/v1/system/orgs")
public class SystemOrgController {

    private final SystemOrgService orgService;
    private final SystemRbacService rbacService;

    public SystemOrgController(SystemOrgService orgService, SystemRbacService rbacService) {
        this.orgService = orgService;
        this.rbacService = rbacService;
    }

    @Operation(summary = "查询组织机构树", description = "支持按名称/编码/负责人关键字及状态过滤，自动保留祖先路径")
    @GetMapping
    public R<List<SystemOrgService.OrgTreeNode>> listOrgTree(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "menu:system:orgs", "sys:org:create", "sys:org:edit", "sys:org:delete");
        return R.ok(orgService.listOrgTree(keyword, status));
    }

    @Operation(summary = "新增组织机构")
    @PostMapping
    public R<SystemOrgService.OrgTreeNode> createOrg(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @RequestBody SystemOrgService.SaveOrgCommand req
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "sys:org:create");
        return R.ok(orgService.createOrg(req));
    }

    @Operation(summary = "更新组织机构", description = "调整上级机构时自动校验防环并级联刷新所有子孙节点的 parentIds 路径")
    @PutMapping("/{id}")
    public R<SystemOrgService.OrgTreeNode> updateOrg(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @PathVariable UUID id,
            @RequestBody SystemOrgService.SaveOrgCommand req
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "sys:org:edit");
        return R.ok(orgService.updateOrg(id, req));
    }

    @Operation(summary = "删除组织机构", description = "事务内级联删除当前机构及其所有下级机构")
    @DeleteMapping("/{id}")
    public R<Void> deleteOrg(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @PathVariable UUID id
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "sys:org:delete");
        orgService.deleteOrg(id);
        return R.ok(null);
    }
}
