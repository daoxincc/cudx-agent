package com.cudx.cloud.runtime.controller;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.runtime.service.SessionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 智能体会话管理 REST 控制器。
 * <p>
 * 负责会话的增删改查、模型绑定切换、历史消息查询以及累计 Token 用量统计。
 */
@Tag(name = "智能体会话", description = "会话管理、历史消息读取与 Token 消耗统计")
@RequirePermission("menu:chat")
@RestController
@RequestMapping("/sessions")
public class SessionController {

    private final SessionService sessionService;

    /**
     * 构造智能体会话管理控制器。
     *
     * @param sessionService 会话与消息服务
     */
    public SessionController(SessionService sessionService) {
        this.sessionService = sessionService;
    }

    /** 创建会话请求体 */
    public record CreateSessionRequest(String title, UUID modelId, UUID agentAppId) {}

    /** 更新会话绑定模型请求体 */
    public record UpdateSessionModelRequest(UUID modelId) {}

    /** 更新会话绑定 Agent 应用请求体 */
    public record UpdateSessionAgentRequest(UUID agentAppId) {}

    /** 更新会话属性（重命名 / 置顶）请求体 */
    public record UpdateSessionRequest(String title, Boolean pinned) {}

    /** 获取会话列表 */
    @Operation(summary = "查询会话列表")
    @GetMapping
    public R<List<Map<String, Object>>> listSessions() {
        return R.ok(sessionService.listSessions());
    }

    /** 创建新会话 */
    @Operation(summary = "创建新会话")
    @PostMapping
    public R<Map<String, Object>> createSession(@RequestBody(required = false) CreateSessionRequest req) {
        String title = req != null ? req.title() : "新对话";
        UUID modelId = req != null ? req.modelId() : null;
        UUID agentAppId = req != null ? req.agentAppId() : null;
        return R.ok(Map.of("id", sessionService.createSession(title, modelId, agentAppId)));
    }

    /** 更新指定会话属性（支持重命名与置顶/取消置顶） */
    @Operation(summary = "更新会话属性")
    @PatchMapping("/{id}")
    public R<Void> updateSession(@PathVariable("id") UUID id, @RequestBody UpdateSessionRequest req) {
        if (req != null) {
            if (req.title() != null) {
                sessionService.renameSession(id, req.title());
            }
            if (req.pinned() != null) {
                sessionService.updateSessionPin(id, req.pinned());
            }
        }
        return R.ok();
    }

    /** 更新指定会话绑定的模型 */
    @Operation(summary = "切换会话绑定模型")
    @PatchMapping("/{id}/model")
    public R<Void> updateSessionModel(@PathVariable("id") UUID id, @RequestBody UpdateSessionModelRequest req) {
        sessionService.updateSessionModel(id, req.modelId());
        return R.ok();
    }

    /** 更新指定会话绑定的 Agent 应用（agentAppId 为 null 表示切回通用助手） */
    @Operation(summary = "切换会话绑定 Agent 应用")
    @PatchMapping("/{id}/agent")
    public R<Void> updateSessionAgent(@PathVariable("id") UUID id,
                                      @RequestBody(required = false) UpdateSessionAgentRequest req) {
        sessionService.updateSessionAgentApp(id, req != null ? req.agentAppId() : null);
        return R.ok();
    }

    /** 删除指定会话 */
    @Operation(summary = "删除会话")
    @DeleteMapping("/{id}")
    public R<Void> deleteSession(@PathVariable("id") UUID id) {
        sessionService.deleteSession(id);
        return R.ok();
    }

    /** 获取指定会话的历史消息 */
    @Operation(summary = "查询会话历史消息")
    @GetMapping("/{id}/messages")
    public R<List<Map<String, Object>>> listMessages(@PathVariable("id") UUID id) {
        return R.ok(sessionService.listMessages(id));
    }

    /** 获取指定会话的累计 Token 消耗统计（输入 / 输出 / 缓存） */
    @Operation(summary = "查询会话 Token 消耗统计")
    @GetMapping("/{id}/usage")
    public R<Map<String, Long>> getSessionUsage(@PathVariable("id") UUID id) {
        return R.ok(sessionService.getSessionTokenUsage(id));
    }
}
