package com.cudx.agent.runtime.api;

import com.cudx.agent.common.api.ApiResponse;
import com.cudx.agent.runtime.nacos.NacosAiRegistryClient;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * Nacos 3.3 AI 资产只读浏览与快捷唤起控制器。
 * <p>
 * 面向前端工作台统一展示 Nacos 3.3 中已上线的 Skill、Prompt 与远程 MCP Server，
 * 资产的编辑、发布与安全审核继续托管于 Nacos 3.3 控制台，避免重复造轮子。
 */
@RestController
@RequestMapping("/api/v1/ai-registry")
public class NacosAiAssetController {

    private final NacosAiRegistryClient registryClient;

    public NacosAiAssetController(NacosAiRegistryClient registryClient) {
        this.registryClient = registryClient;
    }

    /** 查询 Nacos 3.3 已上线 Skill 列表 */
    @GetMapping("/skills")
    public ApiResponse<List<NacosAiRegistryClient.SkillSummary>> listSkills() {
        return ApiResponse.ok(registryClient.listOnlineSkills());
    }

    /** 查看指定 Skill 的 SKILL.md 详情与附带资源文件 */
    @GetMapping("/skills/{name}")
    public ApiResponse<NacosAiRegistryClient.SkillDetail> getSkillDetail(@PathVariable("name") String name) {
        return ApiResponse.ok(registryClient.getSkillDetail(name));
    }

    /** 查询 Nacos 3.3 Prompt 模板列表 */
    @GetMapping("/prompts")
    public ApiResponse<List<Map<String, Object>>> listPrompts() {
        return ApiResponse.ok(registryClient.listPrompts());
    }

    /** 查询 Nacos 3.3 MCP Registry 已注册的 MCP Server 列表 */
    @GetMapping("/mcp")
    public ApiResponse<List<Map<String, Object>>> listMcpServers() {
        return ApiResponse.ok(registryClient.listMcpServers());
    }
}
