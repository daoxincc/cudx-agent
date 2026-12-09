package com.cudx.agent.runtime.tool;

import com.cudx.agent.runtime.nacos.NacosAiRegistryClient;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Nacos 3.3 Skill 渐进式披露（Progressive Disclosure）工具集。
 * <p>
 * 允许 Agent 在运行期动态列出 Nacos 3.3 已上线的 Skill，并在需要时按需拉取对应 {@code SKILL.md}
 * 完整指令与附属资源文件，避免一次性将所有 Skill 塞满上下文窗口。
 */
public class NacosSkillTools {

    private final NacosAiRegistryClient registryClient;
    private final Consumer<Map<String, Object>> onThoughtStep;

    public NacosSkillTools(NacosAiRegistryClient registryClient,
                           Consumer<Map<String, Object>> onThoughtStep) {
        this.registryClient = registryClient;
        this.onThoughtStep = onThoughtStep;
    }

    @Tool(name = "list_skills", description = "列出 Nacos 3.3 AI Registry 中当前所有已上线可用的 Skill 名称与简介。")
    public String listSkills() {
        String stepId = "skill-list-" + UUID.randomUUID().toString().substring(0, 6);
        onThoughtStep.accept(Map.of(
                "stepId", stepId,
                "type", "SKILL",
                "title", "正在查询 Nacos 3.3 已上线 Skill 清单...",
                "status", "RUNNING"
        ));
        List<NacosAiRegistryClient.SkillSummary> skills = registryClient.listOnlineSkills();
        onThoughtStep.accept(Map.of(
                "stepId", stepId,
                "type", "SKILL",
                "title", "已从 Nacos 获取 " + skills.size() + " 个可用 Skill",
                "status", "SUCCESS"
        ));
        if (skills.isEmpty()) {
            return "当前 Nacos 3.3 中暂无已上线的 Skill。";
        }
        StringBuilder sb = new StringBuilder("当前 Nacos 3.3 可用 Skill 列表：\n");
        for (NacosAiRegistryClient.SkillSummary s : skills) {
            sb.append("- ").append(s.name()).append("：").append(s.description()).append("\n");
        }
        return sb.toString();
    }

    @Tool(name = "read_skill", description = "按名称从 Nacos 3.3 读取指定 Skill 的完整 SKILL.md 指令内容及附带资源文件列表。")
    public String readSkill(
            @ToolParam(description = "要读取的 Skill 名称（如 find-skills）") String skillName) {
        String stepId = "skill-read-" + UUID.randomUUID().toString().substring(0, 6);
        onThoughtStep.accept(Map.of(
                "stepId", stepId,
                "type", "SKILL",
                "title", "正在从 Nacos 加载 Skill: " + skillName,
                "status", "RUNNING"
        ));
        try {
            NacosAiRegistryClient.SkillDetail detail = registryClient.getSkillDetail(skillName);
            onThoughtStep.accept(Map.of(
                    "stepId", stepId,
                    "type", "SKILL",
                    "title", "已加载 Skill: " + skillName + "（" + detail.skillMdContent().length() + " 字）",
                    "status", "SUCCESS"
            ));
            StringBuilder sb = new StringBuilder();
            sb.append("=== Skill: ").append(detail.name()).append(" ===\n")
                    .append(detail.skillMdContent());
            if (!detail.resourceFiles().isEmpty()) {
                sb.append("\n\n附带资源文件（可按需调用 read_skill_resource 读取）：\n");
                for (String f : detail.resourceFiles()) {
                    sb.append("- ").append(f).append("\n");
                }
            }
            return sb.toString();
        } catch (Exception ex) {
            onThoughtStep.accept(Map.of(
                    "stepId", stepId,
                    "type", "SKILL",
                    "title", "加载 Skill 失败: " + ex.getMessage(),
                    "status", "ERROR"
            ));
            return "加载 Skill 失败: " + ex.getMessage();
        }
    }

    @Tool(name = "read_skill_resource", description = "读取指定 Nacos Skill 包内的附属参考文件（如 references/xxx.md）。")
    public String readSkillResource(
            @ToolParam(description = "Skill 名称") String skillName,
            @ToolParam(description = "资源文件相对路径") String resourcePath) {
        return registryClient.readSkillResource(skillName, resourcePath);
    }
}
