package com.cudx.cloud.workflow.controller;

import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.workflow.enums.WorkflowErrorCode;
import com.cudx.cloud.workflow.enums.WorkflowTaskQueryMode;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.workflow.dto.AddSignTaskRequest;
import com.cudx.cloud.workflow.dto.HandleTaskRequest;
import com.cudx.cloud.workflow.dto.ReturnTaskRequest;
import com.cudx.cloud.workflow.dto.StartInstanceRequest;
import com.cudx.cloud.workflow.dto.TransferTaskRequest;
import com.cudx.cloud.workflow.dto.WorkflowInstanceDetailVO;
import com.cudx.cloud.workflow.dto.WorkflowPageQuery;
import com.cudx.cloud.workflow.dto.WorkflowStartMetaVO;
import com.cudx.cloud.workflow.dto.WorkflowTaskActionResultVO;
import com.cudx.cloud.workflow.entity.WfCcRecordEntity;
import com.cudx.cloud.workflow.entity.WfInstanceEntity;
import com.cudx.cloud.workflow.entity.WfTaskEntity;
import com.cudx.cloud.workflow.service.WorkflowRuntimeService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.UUID;

/**
 * 工作流实例运行监控与个人审批任务控制器。
 */
@Tag(name = "工作流实例与任务")
@RestController
@RequestMapping("/workflow")
public class WorkflowRuntimeController {

    private final WorkflowRuntimeService runtimeService;

    public WorkflowRuntimeController(WorkflowRuntimeService runtimeService) {
        this.runtimeService = runtimeService;
    }

    @Operation(summary = "获取流程已发布版本的发起表单元数据与字段权限")
    @GetMapping("/definitions/{id}/start-meta")
    public R<WorkflowStartMetaVO> getStartMeta(@PathVariable UUID id) {
        UserContext user = requireUser();
        return R.ok(runtimeService.getStartMeta(user.tenantId(), id));
    }

    @Operation(summary = "发起流程实例")
    @RequirePermission("wf:instance:start")
    @PostMapping("/instances")
    public R<WfInstanceEntity> startInstance(@RequestBody StartInstanceRequest req) {
        return R.ok(runtimeService.startInstance(requireUser(), req));
    }

    @Operation(summary = "分页查询全量流程实例（监控）")
    @RequirePermission("menu:workflow:instances")
    @GetMapping("/instances")
    public R<PageResult<WfInstanceEntity>> pageInstances(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int pageNum,
            @RequestParam(defaultValue = "10") int pageSize
    ) {
        UserContext user = requireUser();
        return R.ok(runtimeService.pageInstances(
                user.tenantId(), new WorkflowPageQuery(keyword, status, pageNum, pageSize)));
    }

    @Operation(summary = "分页查询我发起的流程实例")
    @GetMapping("/instances/my")
    public R<PageResult<WfInstanceEntity>> pageMyStarted(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int pageNum,
            @RequestParam(defaultValue = "10") int pageSize
    ) {
        return R.ok(runtimeService.pageMyStarted(
                requireUser(), new WorkflowPageQuery(keyword, status, pageNum, pageSize)));
    }

    @Operation(summary = "查询流程实例完整详情（含画布、表单权限、轨迹与任务）")
    @GetMapping("/instances/{id}")
    public R<WorkflowInstanceDetailVO> getInstanceDetail(
            @PathVariable UUID id,
            @RequestParam(required = false) UUID taskId
    ) {
        return R.ok(runtimeService.getInstanceDetail(requireUser(), id, taskId));
    }

    @Operation(summary = "终止或撤回流程实例")
    @PostMapping("/instances/{id}/terminate")
    public R<Void> terminateInstance(
            @PathVariable UUID id,
            @RequestBody(required = false) Map<String, String> body
    ) {
        String reason = body != null ? body.get("reason") : "";
        runtimeService.terminateInstance(requireUser(), id, reason);
        return R.ok();
    }

    @Operation(summary = "对执行失败的流程实例从失败节点手动重试")
    @RequirePermission("menu:workflow:instances")
    @PostMapping("/instances/{id}/retry")
    public R<WfInstanceEntity> retryFailedInstance(@PathVariable UUID id) {
        return R.ok(runtimeService.retryFailedInstance(requireUser(), id));
    }

    @Operation(summary = "分页查询我的待办或已办任务")
    @GetMapping("/tasks/my")
    public R<PageResult<WfTaskEntity>> pageMyTasks(
            @RequestParam(defaultValue = WorkflowTaskQueryMode.DEFAULT_MODE) String mode,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int pageNum,
            @RequestParam(defaultValue = "10") int pageSize
    ) {
        return R.ok(runtimeService.pageMyTasks(
                requireUser(), mode, new WorkflowPageQuery(keyword, null, pageNum, pageSize)));
    }

    @Operation(
            summary = "同意人工审批任务",
            description = "仅支持 APPROVE 动作；如需退回/驳回至指定历史节点，请调用 POST /workflow/tasks/{id}/return 接口并指定目标节点。"
    )
    @RequirePermission("wf:task:handle")
    @PostMapping("/tasks/{id}/handle")
    public R<WorkflowTaskActionResultVO> handleTask(@PathVariable UUID id, @RequestBody HandleTaskRequest req) {
        return R.ok(WorkflowTaskActionResultVO.from(runtimeService.handleTask(requireUser(), id, req)));
    }

    @Operation(summary = "转办人工审批任务")
    @RequirePermission("wf:task:handle")
    @PostMapping("/tasks/{id}/transfer")
    public R<Void> transferTask(@PathVariable UUID id, @RequestBody TransferTaskRequest req) {
        runtimeService.transferTask(requireUser(), id, req);
        return R.ok();
    }

    @Operation(summary = "对审批任务执行前加签 / 后加签")
    @RequirePermission("wf:task:handle")
    @PostMapping("/tasks/{id}/add-sign")
    public R<Void> addSignTask(@PathVariable UUID id, @RequestBody AddSignTaskRequest req) {
        runtimeService.addSignTask(requireUser(), id, req);
        return R.ok();
    }

    @Operation(summary = "将审批任务退回至指定历史节点")
    @RequirePermission("wf:task:handle")
    @PostMapping("/tasks/{id}/return")
    public R<WorkflowTaskActionResultVO> returnTask(@PathVariable UUID id, @RequestBody ReturnTaskRequest req) {
        return R.ok(WorkflowTaskActionResultVO.from(runtimeService.returnTask(requireUser(), id, req)));
    }

    @Operation(summary = "分页查询抄送给我的流程记录")
    @GetMapping("/cc/my")
    public R<PageResult<WfCcRecordEntity>> pageMyCc(
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int pageNum,
            @RequestParam(defaultValue = "10") int pageSize
    ) {
        return R.ok(runtimeService.pageMyCc(
                requireUser(), new WorkflowPageQuery(keyword, null, pageNum, pageSize)));
    }

    @Operation(summary = "标记单条抄送记录为已读")
    @PostMapping("/cc/{id}/read")
    public R<Void> markCcRead(@PathVariable UUID id) {
        runtimeService.markCcRead(requireUser(), id);
        return R.ok();
    }

    @Operation(summary = "将我的全部抄送标记为已读")
    @PostMapping("/cc/read-all")
    public R<Void> markAllCcRead() {
        runtimeService.markAllCcRead(requireUser());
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
