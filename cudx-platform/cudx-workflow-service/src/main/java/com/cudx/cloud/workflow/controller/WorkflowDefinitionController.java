package com.cudx.cloud.workflow.controller;

import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.workflow.dto.PublishDefinitionRequest;
import com.cudx.cloud.workflow.dto.SaveDefinitionRequest;
import com.cudx.cloud.workflow.dto.SaveGraphRequest;
import com.cudx.cloud.workflow.dto.WorkflowPageQuery;
import com.cudx.cloud.workflow.entity.WfDefinitionEntity;
import com.cudx.cloud.workflow.service.WorkflowDefinitionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 工作流定义与版本发布控制器。
 */
@Tag(name = "工作流定义管理")
@RestController
@RequestMapping("/workflow/definitions")
public class WorkflowDefinitionController {

    private final WorkflowDefinitionService definitionService;

    public WorkflowDefinitionController(WorkflowDefinitionService definitionService) {
        this.definitionService = definitionService;
    }

    @Operation(summary = "分页查询流程定义列表")
    @RequirePermission("menu:workflow:definitions")
    @GetMapping
    public R<PageResult<WfDefinitionEntity>> page(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int pageNum,
            @RequestParam(defaultValue = "10") int pageSize
    ) {
        UserContext user = requireUser();
        return R.ok(definitionService.pageDefinitions(
                user.tenantId(), new WorkflowPageQuery(keyword, status, pageNum, pageSize)));
    }

    @Operation(summary = "查询已发布可用流程列表")
    @GetMapping("/published")
    public R<List<WfDefinitionEntity>> listPublished() {
        UserContext user = requireUser();
        return R.ok(definitionService.listPublished(user.tenantId()));
    }

    @Operation(summary = "查询流程定义详情")
    @GetMapping("/{id}")
    public R<WfDefinitionEntity> getById(@PathVariable UUID id) {
        UserContext user = requireUser();
        return R.ok(definitionService.getById(user.tenantId(), id));
    }

    @Operation(summary = "新增流程定义")
    @RequirePermission("wf:def:create")
    @PostMapping
    public R<WfDefinitionEntity> create(@RequestBody SaveDefinitionRequest req) {
        return R.ok(definitionService.create(requireUser(), req));
    }

    @Operation(summary = "更新流程定义基本信息")
    @RequirePermission("wf:def:edit")
    @PutMapping("/{id}")
    public R<WfDefinitionEntity> update(@PathVariable UUID id, @RequestBody SaveDefinitionRequest req) {
        return R.ok(definitionService.update(requireUser(), id, req));
    }

    @Operation(summary = "保存流程画布与动态表单草稿")
    @RequirePermission("wf:def:edit")
    @PutMapping("/{id}/graph")
    public R<WfDefinitionEntity> saveGraph(@PathVariable UUID id, @RequestBody SaveGraphRequest req) {
        return R.ok(definitionService.saveGraph(requireUser(), id, req));
    }

    @Operation(summary = "发布流程新版本")
    @RequirePermission("wf:def:publish")
    @PostMapping("/{id}/publish")
    public R<WfDefinitionEntity> publish(
            @PathVariable UUID id,
            @RequestBody(required = false) PublishDefinitionRequest req
    ) {
        if (req == null || req.expectedUpdatedAt() == null) {
            // 发布流程必须携带草稿修订时间，请刷新页面后重试
            throw BusinessException.of(WorkflowErrorCode.DEFINITION_DRAFT_REVISION_REQUIRED);
        }
        return R.ok(definitionService.publish(requireUser(), id, req));
    }

    @Operation(summary = "切换流程启停状态")
    @RequirePermission("wf:def:edit")
    @PutMapping("/{id}/status")
    public R<WfDefinitionEntity> toggleStatus(@PathVariable UUID id, @RequestBody Map<String, String> body) {
        return R.ok(definitionService.toggleStatus(requireUser(), id, body != null ? body.get("status") : ""));
    }

    @Operation(summary = "删除流程定义")
    @RequirePermission("wf:def:delete")
    @DeleteMapping("/{id}")
    public R<Void> delete(@PathVariable UUID id) {
        definitionService.delete(requireUser(), id);
        return R.ok();
    }

    /**
     * 获取当前已认证的用户上下文，未登录或会话失效时抛出异常。
     *
     * @return 当前用户上下文
     */
    private UserContext requireUser() {
        UserContext user = UserContextHolder.get();
        if (user == null || !user.isAuthenticated() || user.userId() == null) {
            // 未登录或登录已失效
            throw BusinessException.of(WorkflowErrorCode.LOGIN_EXPIRED);
        }
        return user;
    }
}
