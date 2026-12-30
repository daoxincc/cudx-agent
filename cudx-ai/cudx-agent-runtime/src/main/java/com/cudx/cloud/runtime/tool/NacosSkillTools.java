package com.cudx.cloud.runtime.tool;

import com.cudx.cloud.runtime.enums.ThoughtStepType;
import com.cudx.cloud.runtime.enums.TraceStatus;
import com.cudx.cloud.runtime.nacos.NacosAiRegistryClient;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 技能（Skill）渐进式披露工具集。
 * <p>
 * 严格按当前用户角色已获授权的 {@code allowedSkillNames} 白名单过滤与鉴权，
 * 且所有工具描述、思考过程节点与返回文案均不暴露底层注册中心实现细节。
 */
public class NacosSkillTools {

    private final NacosAiRegistryClient registryClient;
    private final Set<String> allowedSkillNames;
    private final Consumer<Map<String, Object>> onThoughtStep;

    /**
     * 构造技能渐进式披露工具集。
     *
     * @param registryClient    Nacos AI 资产注册中心客户端
     * @param allowedSkillNames 当前用户角色已获授权的技能白名单集合
     * @param onThoughtStep     思考步骤事件回调
     */
    public NacosSkillTools(NacosAiRegistryClient registryClient,
                           Set<String> allowedSkillNames,
                           Consumer<Map<String, Object>> onThoughtStep) {
        this.registryClient = registryClient;
        this.allowedSkillNames = allowedSkillNames != null ? Set.copyOf(allowedSkillNames) : Set.of();
        this.onThoughtStep = onThoughtStep;
    }

    /**
     * 列出当前用户已获授权可用的技能名称与简介。
     *
     * @return 格式化后的可用技能列表文本
     */
    @Tool(name = "list_skills", description = "列出当前用户已获授权可用的技能（Skill）名称与简介。")
    public String listSkills() {
        String stepId = "skill-list-" + UUID.randomUUID().toString().substring(0, 6);
        onThoughtStep.accept(Map.of(
                "stepId", stepId,
                "type", ThoughtStepType.SKILL.name(),
                "title", "正在查询当前已授权技能清单...",
                "status", TraceStatus.RUNNING.name()
        ));
        List<NacosAiRegistryClient.SkillSummary> skills = registryClient.listOnlineSkills().stream()
                .filter(s -> allowedSkillNames.contains(s.name()))
                .toList();
        onThoughtStep.accept(Map.of(
                "stepId", stepId,
                "type", ThoughtStepType.SKILL.name(),
                "title", "已获取 " + skills.size() + " 个可用技能",
                "status", TraceStatus.SUCCESS.name()
        ));
        if (skills.isEmpty()) {
            return "当前角色暂无已授权可用的技能。";
        }
        StringBuilder sb = new StringBuilder("当前已授权可用技能列表：\n");
        for (NacosAiRegistryClient.SkillSummary s : skills) {
            sb.append("- ").append(s.name()).append("：").append(s.description()).append("\n");
        }
        return sb.toString();
    }

    /**
     * 按名称读取当前用户已获授权技能的完整执行规范及附带资源文件列表。
     *
     * @param skillName 要读取的技能名称
     * @return 技能规范正文与附属资源列表文本
     */
    @Tool(name = "read_skill", description = "按名称读取当前用户已获授权技能的完整执行规范及附带资源文件列表。")
    public String readSkill(
            @ToolParam(description = "要读取的技能名称") String skillName) {
        String normalized = skillName != null ? skillName.trim() : "";
        String stepId = "skill-read-" + UUID.randomUUID().toString().substring(0, 6);
        if (!allowedSkillNames.contains(normalized)) {
            onThoughtStep.accept(Map.of(
                    "stepId", stepId,
                    "type", ThoughtStepType.SKILL.name(),
                    "title", "技能无使用权限: " + normalized,
                    "status", TraceStatus.ERROR.name()
            ));
            return "无权使用技能「" + normalized + "」，当前角色未获得该技能授权。";
        }

        onThoughtStep.accept(Map.of(
                "stepId", stepId,
                "type", ThoughtStepType.SKILL.name(),
                "title", "正在加载技能: " + normalized,
                "status", TraceStatus.RUNNING.name()
        ));
        try {
            NacosAiRegistryClient.SkillDetail detail = registryClient.getSkillDetail(normalized);
            onThoughtStep.accept(Map.of(
                    "stepId", stepId,
                    "type", ThoughtStepType.SKILL.name(),
                    "title", "已加载技能: " + normalized + "（" + detail.skillMdContent().length() + " 字）",
                    "status", TraceStatus.SUCCESS.name()
            ));
            StringBuilder sb = new StringBuilder();
            sb.append("=== 技能规范: ").append(detail.name()).append(" ===\n")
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
                    "type", ThoughtStepType.SKILL.name(),
                    "title", "加载技能失败",
                    "status", TraceStatus.ERROR.name()
            ));
            return "加载技能失败，请稍后重试。";
        }
    }

    /**
     * 读取指定已授权技能的附属参考文件内容。
     *
     * @param skillName    技能名称
     * @param resourcePath 资源文件相对路径
     * @return 附属资源文件文本内容
     */
    @Tool(name = "read_skill_resource", description = "读取指定已授权技能的附属参考文件（如 references/xxx.md）。")
    public String readSkillResource(
            @ToolParam(description = "技能名称") String skillName,
            @ToolParam(description = "资源文件相对路径") String resourcePath) {
        String normalized = skillName != null ? skillName.trim() : "";
        if (!allowedSkillNames.contains(normalized)) {
            return "无权读取技能「" + normalized + "」的附属资源，当前角色未获得该技能授权。";
        }
        return registryClient.readSkillResource(normalized, resourcePath);
    }
}
