package com.cudx.cloud.runtime.controller;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.RequirePermission;
import com.cudx.cloud.runtime.entity.LongTermMemoryEntity;
import com.cudx.cloud.runtime.service.MemoryService;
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
 * 用户长期记忆管理 REST 控制器（我的记忆透明可控）。
 */
@Tag(name = "长期记忆管理", description = "用户个人长期记忆的查询、新增、编辑与删除")
@RequirePermission("menu:chat")
@RestController
@RequestMapping("/memories")
public class MemoryController {

    private final MemoryService memoryService;

    /**
     * 构造长期记忆控制器。
     *
     * @param memoryService 长期记忆业务服务
     */
    public MemoryController(MemoryService memoryService) {
        this.memoryService = memoryService;
    }

    /** 新增或编辑长期记忆请求体 */
    public record SaveMemoryRequest(String category, String content, Float importance, String agentId) {}

    /** 查询当前登录用户的长期记忆列表 */
    @Operation(summary = "查询我的长期记忆列表")
    @GetMapping
    public R<List<LongTermMemoryEntity>> listMyMemories(
            @RequestParam(value = "category", required = false) String category,
            @RequestParam(value = "keyword", required = false) String keyword) {
        return R.ok(memoryService.listMyMemories(category, keyword));
    }

    /** 手动新增长期记忆 */
    @Operation(summary = "新增长期记忆")
    @PostMapping
    public R<Map<String, Object>> createMemory(@RequestBody SaveMemoryRequest req) {
        UUID id = memoryService.createMyMemory(new MemoryService.SaveMemoryCommand(
                req.category(), req.content(), req.importance(), req.agentId()));
        return R.ok(Map.of("id", id));
    }

    /** 编辑指定长期记忆 */
    @Operation(summary = "编辑长期记忆")
    @PutMapping("/{id}")
    public R<Void> updateMemory(@PathVariable("id") UUID id, @RequestBody SaveMemoryRequest req) {
        memoryService.updateMyMemory(id, new MemoryService.SaveMemoryCommand(
                req.category(), req.content(), req.importance(), req.agentId()));
        return R.ok();
    }

    /** 删除指定长期记忆 */
    @Operation(summary = "删除长期记忆")
    @DeleteMapping("/{id}")
    public R<Void> deleteMemory(@PathVariable("id") UUID id) {
        memoryService.deleteMyMemory(id);
        return R.ok();
    }
}
